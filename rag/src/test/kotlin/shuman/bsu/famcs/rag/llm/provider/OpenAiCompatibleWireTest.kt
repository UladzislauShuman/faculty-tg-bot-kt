package shuman.bsu.famcs.rag.llm.provider

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.llm.configuration.properties.LlmProperties
import shuman.bsu.famcs.rag.llm.exception.LlmAuthenticationException
import shuman.bsu.famcs.rag.llm.exception.LlmException
import shuman.bsu.famcs.rag.llm.exception.LlmRateLimitException
import shuman.bsu.famcs.rag.llm.exception.LlmRequestRejectedException
import shuman.bsu.famcs.rag.llm.exception.LlmServerException
import shuman.bsu.famcs.rag.llm.model.LlmMessage
import shuman.bsu.famcs.rag.llm.model.ProviderCall
import shuman.bsu.famcs.rag.llm.model.TokenUsage
import shuman.bsu.famcs.rag.llm.provider.implementation.ChatModelProvider
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Что реально уходит по сети провайдеру с OpenAI-совместимым интерфейсом (YandexGPT, DeepSeek, Qwen) и как разбираются его ответы.
 * Вместо провайдера — локальный HTTP-сервер: тест проверяет формат запроса и перевод кодов ответа в наши ошибки.
 */
class OpenAiCompatibleWireTest {
    private class Captured(val path: String, val headers: Map<String, String>, val body: String)

    private val captured = CopyOnWriteArrayList<Captured>()
    private var server: HttpServer? = null
    private val json = JsonMapper()
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val client = HttpClient.newHttpClient()

    private fun startServer(backlog: Int = 0, respond: (HttpExchange) -> Pair<Int, String>): String {
        val http = HttpServer.create(InetSocketAddress("localhost", 0), backlog)
        http.executor = executor
        http.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            captured += Captured(
                path = exchange.requestURI.path,
                headers = exchange.requestHeaders.entries.associate { (key, values) -> key.lowercase() to values.first() },
                body = body,
            )
            val (status, payload) = respond(exchange)
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        server = http
        return "http://localhost:${http.address.port}/v1"
    }

    @AfterEach
    fun stop() {
        server?.stop(0)
        executor.shutdownNow()
        client.close()
    }

    private fun provider(
        baseUrl: String,
        requestBody: Map<String, String> = emptyMap(),
        providerType: LlmProperties.ProviderType = LlmProperties.ProviderType.OPENAI_COMPATIBLE,
    ): ChatModelProvider {
        val properties = LlmProperties.ProviderProperties(
            type = providerType,
            baseUrl = baseUrl,
            apiKey = "test-api-key",
            defaultModel = "gpt://folder/yandexgpt-lite/latest",
            httpTimeout = Duration.ofSeconds(5),
            maxConcurrentCalls = 1,
            headers = mapOf("x-folder-id" to "folder-42"),
            requestBody = requestBody,
            ollama = LlmProperties.OllamaProperties(4096, 20, 1.1, 64, 7),
        )
        return ChatModelProvider("yandex", properties, SimpleMeterRegistry(), client::sendAsync)
    }

    private val call = ProviderCall(
        model = "gpt://folder/yandexgpt-lite/latest",
        messages = listOf(
            LlmMessage.system("Ты бот"),
            LlmMessage.user("Привет"),
            LlmMessage.assistant("Здравствуйте"),
            LlmMessage.user("Как дела?"),
        ),
        temperature = 0.3,
        topP = 0.9,
        maxOutputTokens = 77,
    )

    private val okBody = """
        {"id":"1","object":"chat.completion","created":1,"model":"yandexgpt-lite",
         "choices":[{"index":0,"message":{"role":"assistant","content":"Привет!"},"finish_reason":"stop"}],
         "usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}
    """.trimIndent()

    @Test
    fun `запрос идёт на chat completions с ключом, заголовком каталога и параметрами генерации`() = runBlocking<Unit> {
        val reply = provider(startServer { 200 to okBody }).chat(call)

        assertEquals("Привет!", reply.text)
        assertEquals(TokenUsage(12, 3), reply.usage)

        val request = captured.single()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-api-key", request.headers["authorization"])
        assertEquals("folder-42", request.headers["x-folder-id"])

        val body = json.readTree(request.body)
        assertEquals("gpt://folder/yandexgpt-lite/latest", body.get("model").asString())
        assertEquals(0.3, body.get("temperature").doubleValue())
        assertEquals(0.9, body.get("top_p").doubleValue())
        val messages = body.get("messages")
        assertEquals(
            listOf("system", "user", "assistant", "user"),
            (0 until messages.size()).map { messages.get(it).get("role").asString() },
        )
        // Какое имя параметра длины ответа отправляется, важно для провайдера: зафиксировано, чтобы смена библиотеки не прошла молча.
        val limitField = listOf("max_tokens", "max_completion_tokens").filter { body.has(it) }
        assertEquals(1, limitField.size, "ровно одно поле лимита ответа: $limitField")
        assertEquals("max_tokens", limitField.single(), "LangChain4j 1.15 отправляет max_tokens")
        assertEquals(77, body.get(limitField.single()).intValue())
    }

    @Test
    fun `дополнительные поля тела запроса уходят провайдеру, в том числе вложенные`() = runBlocking<Unit> {
        val extra = mapOf("thinking" to """{"type":"disabled"}""", "enable_thinking" to "false", "seed" to "7", "note" to "текст")

        provider(startServer { 200 to okBody }, requestBody = extra).chat(call)

        val body = json.readTree(captured.single().body)
        assertEquals("disabled", body.get("thinking").get("type").asString(), "отключение рассуждений DeepSeek дошло до сервера")
        assertEquals(false, body.get("enable_thinking").booleanValue(), "булево значение осталось булевым, а не строкой")
        assertEquals(7, body.get("seed").intValue())
        assertEquals("текст", body.get("note").asString(), "не JSON остаётся строкой")
    }

    @Test
    fun `без дополнительных полей тело запроса стандартное`() = runBlocking<Unit> {
        provider(startServer { 200 to okBody }).chat(call)

        assertTrue(!json.readTree(captured.single().body).has("thinking"))
    }

    @Test
    fun `LLM получает сто вызовов одной модели за секунду до первого ответа`() = runBlocking<Unit> {
        val count = 100
        val arrivals = CountDownLatch(count)
        val release = CountDownLatch(1)
        val lastArrival = AtomicLong()
        val provider = provider(
            startServer(backlog = count) {
                if (captured.size > 1) {
                    lastArrival.accumulateAndGet(System.nanoTime(), ::maxOf)
                    arrivals.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                200 to okBody
            },
        )
        provider.chat(call)
        val started = System.nanoTime()
        val calls = List(count) { async(start = CoroutineStart.UNDISPATCHED) { provider.chat(call) } }
        try {
            assertTrue(arrivals.await(3, TimeUnit.SECONDS), "Заглушка получила ${count - arrivals.count} из $count")
            val elapsed = Duration.ofNanos(lastArrival.get() - started)
            assertTrue(elapsed <= Duration.ofSeconds(1), "Последний из $count вызовов дошёл через ${elapsed.toMillis()} мс")
            assertTrue(calls.none { it.isCompleted })
        } finally {
            release.countDown()
        }
        assertEquals(count, calls.awaitAll().count { it.text == "Привет!" })
    }

    @Test
    fun `Ollama получает параметры контекста, генерации и выключенное рассуждение`() = runBlocking<Unit> {
        val url = startServer {
            200 to """{"model":"ollama-model","message":{"content":"Ответ"},"prompt_eval_count":8,"eval_count":4}"""
        }.removeSuffix("/v1")
        val reply = provider(url, providerType = LlmProperties.ProviderType.OLLAMA).chat(call)

        val request = captured.single()
        assertEquals("/api/chat", request.path)
        val body = json.readTree(request.body)
        assertEquals(false, body.get("stream").booleanValue())
        assertEquals(false, body.get("think").booleanValue())
        val options = body.get("options")
        assertEquals(4096, options.get("num_ctx").intValue())
        assertEquals(20, options.get("top_k").intValue())
        assertEquals(1.1, options.get("repeat_penalty").doubleValue())
        assertEquals(64, options.get("repeat_last_n").intValue())
        assertEquals(7, options.get("seed").intValue())
        assertEquals(77, options.get("num_predict").intValue())
        assertEquals(TokenUsage(8, 4), reply.usage)
    }

    @Test
    fun `коды ответа провайдера переводятся в наши ошибки`() = runBlocking<Unit> {
        suspend fun errorFor(status: Int): LlmException {
            captured.clear()
            server?.stop(0)
            val url = startServer { status to """{"error":{"message":"сбой $status","type":"x"}}""" }
            return assertFailsWith<LlmException> { provider(url).chat(call) }
        }

        assertTrue(errorFor(429) is LlmRateLimitException)
        assertTrue(errorFor(401) is LlmAuthenticationException)
        assertTrue(errorFor(500) is LlmServerException)
        assertTrue(errorFor(400) is LlmRequestRejectedException)
    }
}
