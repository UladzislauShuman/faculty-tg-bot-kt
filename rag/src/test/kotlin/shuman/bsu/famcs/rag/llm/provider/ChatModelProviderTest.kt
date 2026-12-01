package shuman.bsu.famcs.rag.llm.provider

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.llm.configuration.properties.LlmProperties
import shuman.bsu.famcs.rag.llm.exception.LlmAuthenticationException
import shuman.bsu.famcs.rag.llm.exception.LlmQuotaExhaustedException
import shuman.bsu.famcs.rag.llm.exception.LlmRateLimitException
import shuman.bsu.famcs.rag.llm.exception.LlmRequestRejectedException
import shuman.bsu.famcs.rag.llm.exception.LlmTimeoutException
import shuman.bsu.famcs.rag.llm.model.LlmMessage
import shuman.bsu.famcs.rag.llm.model.ProviderCall
import shuman.bsu.famcs.rag.llm.model.TokenUsage
import shuman.bsu.famcs.rag.llm.provider.implementation.ChatModelProvider
import shuman.bsu.famcs.rag.llm.service.ReplyValidator
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import javax.net.ssl.SSLSession
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatModelProviderTest {
    private val meters = SimpleMeterRegistry()
    private val call = ProviderCall("test-model", listOf(LlmMessage.user("Привет")), 0.1, 0.8, 64)

    private fun provider(
        type: LlmProperties.ProviderType = LlmProperties.ProviderType.OPENAI_COMPATIBLE,
        send: (HttpRequest) -> CompletableFuture<HttpResponse<String>>,
    ) = ChatModelProvider(
        name = "test",
        properties = LlmProperties.ProviderProperties(
            type = type,
            baseUrl = if (type == LlmProperties.ProviderType.OLLAMA) "http://localhost" else "http://localhost/v1",
            apiKey = "test",
            defaultModel = call.model,
            httpTimeout = Duration.ofSeconds(5),
            maxConcurrentCalls = 100,
            ollama = LlmProperties.OllamaProperties(4096, 20, 1.1, 64, 7),
        ),
        meters = meters,
        sendAsync = { request, _ -> send(request) },
    )

    private fun provider(status: Int, body: String) = provider { request ->
        CompletableFuture.completedFuture(Response(status, body, request))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `сто вызовов к одной модели одновременно ждут HTTP и освобождают места по отмене`() = runTest {
        val pending = mutableListOf<CompletableFuture<HttpResponse<String>>>()
        val provider = provider { CompletableFuture<HttpResponse<String>>().also(pending::add) }
        val managed = ManagedProvider(
            provider = provider,
            maxConcurrentCalls = 100,
            breaker = CircuitBreaker.ofDefaults("test"),
            validator = ReplyValidator(LlmProperties.ReplyValidationProperties(1, 10, 3)),
            clock = Clock.systemUTC(),
        )
        val calls = List(101) { async { managed.call(call, Duration.ofSeconds(10)) } }
        runCurrent()

        assertEquals(100, pending.size)
        val started = meters
            .get("llm.http.started")
            .tag("model", call.model)
            .counter()
        assertEquals(100.0, started.count())
        val active = meters
            .get("llm.http.in.flight")
            .tag("model", call.model)
            .longTaskTimer()
        assertEquals(100, active.activeTasks())
        assertTrue(calls.none { it.isCompleted })

        assertEquals(0, managed.availablePermits)
        calls.last().cancelAndJoin()
        calls.dropLast(1).forEach { it.cancelAndJoin() }
        assertEquals(100, managed.availablePermits)
        assertTrue(pending.all { it.isCancelled })
        assertEquals(0, active.activeTasks())
    }

    @Test
    fun `истечение HTTP бюджета отменяет future и освобождает место`() = runTest {
        val response = CompletableFuture<HttpResponse<String>>()
        assertFailsWith<LlmTimeoutException> { provider { response }.chat(call) }
        assertTrue(response.isCancelled)
        assertEquals(0, meters.get("llm.http.in.flight").longTaskTimer().activeTasks())
    }

    @Test
    fun `модель и расход токенов берутся из ответа если присутствуют`() = runTest {
        val body = """{"model":"echo-model","choices":[{"message":{"content":"Привет!"}}],
            "usage":{"prompt_tokens":40,"completion_tokens":7}}"""
        val reply = provider(200, body).chat(call)
        assertEquals("Привет!", reply.text)
        assertEquals(TokenUsage(40, 7), reply.usage)
        assertEquals("echo-model", reply.model)

        val withoutUsage = provider(200, """{"choices":[{"message":{"content":"Привет!"}}]}""").chat(call)
        assertNull(withoutUsage.usage)
        assertEquals(call.model, withoutUsage.model)
    }

    @Test
    fun `Ollama возвращает токены из отдельных полей ответа`() = runTest {
        val payload = """{"model":"ollama-model","message":{"content":"Ответ"},"prompt_eval_count":8,"eval_count":4}"""
        var sent: HttpRequest? = null
        val provider = provider(type = LlmProperties.ProviderType.OLLAMA) { request ->
            sent = request
            CompletableFuture.completedFuture(Response(200, payload, request))
        }
        val reply = provider.chat(call)
        val request = requireNotNull(sent)
        assertEquals("/api/chat", request.uri().path)
        assertTrue(request.headers().firstValue("Authorization").isEmpty)
        assertEquals("Ответ", reply.text)
        assertEquals(TokenUsage(8, 4), reply.usage)
        assertEquals("ollama-model", reply.model)
    }

    @Test
    fun `Alibaba отличает окончание пакета от временного ограничения токенов`() = runTest {
        val exhausted = """{"error":{"message":"Free quota exhausted.","code":"insufficient_quota"}}"""
        val tpm = """{"error":{"message":"Throttling.AllocationQuota","code":"insufficient_quota"}}"""
        assertFailsWith<LlmQuotaExhaustedException> { provider(403, exhausted).chat(call) }
        assertFailsWith<LlmQuotaExhaustedException> { provider(429, exhausted).chat(call) }
        assertFailsWith<LlmQuotaExhaustedException> { provider(403, "AccessDenied.Unpurchased").chat(call) }
        assertFailsWith<LlmQuotaExhaustedException> { provider(402, "нет денег").chat(call) }
        assertFailsWith<LlmRateLimitException> { provider(429, tpm).chat(call) }
        assertFailsWith<LlmAuthenticationException> { provider(403, "Invalid API-key provided").chat(call) }
    }

    @Test
    fun `тело ошибки провайдера не попадает в сообщение исключения`() = runTest {
        val error = assertFailsWith<LlmRequestRejectedException> { provider(400, "СЕКРЕТНЫЙ_МАРКЕР").chat(call) }
        assertTrue("СЕКРЕТНЫЙ_МАРКЕР" !in error.message.orEmpty())
        assertTrue("HTTP 400" in error.message.orEmpty())
    }

    private class Response(private val status: Int, private val payload: String, private val request: HttpRequest) : HttpResponse<String> {
        override fun statusCode() = status

        override fun body() = payload

        override fun request() = request

        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }

        override fun version() = HttpClient.Version.HTTP_1_1

        override fun uri(): URI = request.uri()

        override fun previousResponse(): Optional<HttpResponse<String>> = Optional.empty()

        override fun sslSession(): Optional<SSLSession> = Optional.empty()
    }
}
