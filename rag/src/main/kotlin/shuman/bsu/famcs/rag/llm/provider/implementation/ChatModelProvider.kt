package shuman.bsu.famcs.rag.llm.provider.implementation

import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import shuman.bsu.famcs.rag.llm.configuration.properties.LlmProperties.ProviderProperties
import shuman.bsu.famcs.rag.llm.configuration.properties.LlmProperties.ProviderType
import shuman.bsu.famcs.rag.llm.exception.LlmAuthenticationException
import shuman.bsu.famcs.rag.llm.exception.LlmException
import shuman.bsu.famcs.rag.llm.exception.LlmQuotaExhaustedException
import shuman.bsu.famcs.rag.llm.exception.LlmRateLimitException
import shuman.bsu.famcs.rag.llm.exception.LlmRequestRejectedException
import shuman.bsu.famcs.rag.llm.exception.LlmServerException
import shuman.bsu.famcs.rag.llm.exception.LlmTimeoutException
import shuman.bsu.famcs.rag.llm.model.ProviderCall
import shuman.bsu.famcs.rag.llm.model.ProviderReply
import shuman.bsu.famcs.rag.llm.model.TokenUsage
import shuman.bsu.famcs.rag.llm.provider.LlmProvider
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toKotlinDuration

/** Клиент OpenAI-совместимого API и Ollama. Каждый запрос ждёт HTTP-ответ без выделенного потока. */
class ChatModelProvider(
    override val name: String,
    private val properties: ProviderProperties,
    private val meters: MeterRegistry,
    private val sendAsync: (HttpRequest, HttpResponse.BodyHandler<String>) -> CompletableFuture<HttpResponse<String>>,
) : LlmProvider {
    private val json = JsonMapper()
    private val ollama = when (properties.type) {
        ProviderType.OLLAMA -> requireNotNull(properties.ollama) { "Для провайдера '$name' нужен блок ollama" }
        ProviderType.OPENAI_COMPATIBLE -> null
    }
    private val endpoint = URI.create(properties.baseUrl.trimEnd('/') + if (ollama == null) "/chat/completions" else "/api/chat")
    private val headers = if (ollama == null) {
        require(!properties.apiKey.isNullOrBlank()) { "Для провайдера '$name' нужен ключ API" }
        mapOf("Authorization" to "Bearer ${properties.apiKey}") + properties.headers
    } else {
        properties.headers
    }
    private val requestBody = properties.requestBody.mapValues { (_, value) ->
        runCatching { json.readValue(value, Any::class.java) }.getOrNull() ?: value
    }

    override suspend fun chat(call: ProviderCall): ProviderReply {
        try {
            val response = exchange(call)
            val status = response.statusCode()
            if (status !in HTTP_SUCCESS) throw rejection(status, response.body())
            return parse(json.readTree(response.body()), call.model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            throw e
        } catch (e: HttpTimeoutException) {
            throw LlmTimeoutException("Провайдер '$name': таймаут HTTP", e)
        } catch (e: Exception) {
            // Ошибка разбора JSON может содержать фрагмент ответа или вопроса.
            throw LlmServerException("Провайдер '$name': ${e.javaClass.simpleName}")
        }
    }

    /** Бюджет HTTP покрывает и чтение тела. Отмена await отменяет исходный HTTP future. */
    private suspend fun exchange(call: ProviderCall): HttpResponse<String> {
        val request = request(call)
        val started = meters.counter("llm.http.started", "provider", name, "model", call.model)
        val inFlight = meters.more().longTaskTimer("llm.http.in.flight", "provider", name, "model", call.model)
        return withTimeoutOrNull(properties.httpTimeout.toKotlinDuration()) {
            val sample = inFlight.start()
            try {
                val response = sendAsync(request, HttpResponse.BodyHandlers.ofString())
                started.increment()
                response.await()
            } finally {
                sample.stop()
            }
        } ?: throw LlmTimeoutException("Провайдер '$name': таймаут HTTP")
    }

    /** Форматы API отличаются полями генерации, но передают одни и те же роли диалога. */
    private fun request(call: ProviderCall): HttpRequest {
        val body = mapOf(
            "model" to call.model,
            "messages" to call.messages.map { mapOf("role" to it.author.name.lowercase(), "content" to it.content) },
            "stream" to false,
        ) + if (ollama == null) {
            mapOf("temperature" to call.temperature, "top_p" to call.topP, "max_tokens" to call.maxOutputTokens) + requestBody
        } else {
            mapOf(
                "think" to false,
                "options" to buildMap {
                    put("temperature", call.temperature)
                    put("top_p", call.topP)
                    put("num_predict", call.maxOutputTokens)
                    put("num_ctx", ollama.contextTokens)
                    put("top_k", ollama.topK)
                    put("repeat_penalty", ollama.repeatPenalty)
                    put("repeat_last_n", ollama.repeatLastTokens)
                    ollama.seed?.let { put("seed", it) }
                },
            )
        }
        val request = HttpRequest.newBuilder(endpoint).timeout(properties.httpTimeout)
        headers.forEach { (key, value) -> request.setHeader(key, value) }
        return request
            .setHeader("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
            .build()
    }

    /** При отсутствии счётчиков цепочка сама оценивает расход токенов. */
    private fun parse(body: JsonNode, requestedModel: String): ProviderReply {
        val message = if (ollama == null) {
            body.path("choices").path(0).path("message")
        } else {
            body.path("message")
        }
        if (message.path("refusal").asString("").isNotBlank()) {
            throw LlmRequestRejectedException("Провайдер '$name': сработал фильтр содержимого")
        }
        val usage = if (ollama == null) {
            val usage = body.path("usage")
            tokenUsage(usage.path("prompt_tokens"), usage.path("completion_tokens"))
        } else {
            tokenUsage(body.path("prompt_eval_count"), body.path("eval_count"))
        }
        return ProviderReply(
            text = message.path("content").asString(""),
            usage = usage,
            model = body.path("model").asString(requestedModel),
        )
    }

    private fun tokenUsage(input: JsonNode, output: JsonNode): TokenUsage? =
        if (input.isIntegralNumber && output.isIntegralNumber) TokenUsage(input.asInt(), output.asInt()) else null

    /** Alibaba различает исчерпанный пакет и временный лимит 429 по содержимому ошибки. */
    private fun rejection(status: Int, body: String): LlmException {
        val label = "Провайдер '$name': HTTP $status"
        val quotaMarkers = if (status == HTTP_TOO_MANY_REQUESTS) HARD_QUOTA_MARKERS else QUOTA_MARKERS
        if (status == HTTP_PAYMENT_REQUIRED || quotaMarkers.any { body.contains(it, ignoreCase = true) }) {
            return LlmQuotaExhaustedException("$label (квота модели исчерпана)")
        }
        return when {
            status == HTTP_TOO_MANY_REQUESTS -> LlmRateLimitException("$label (лимит частоты)")
            status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN -> LlmAuthenticationException(label)
            status == HTTP_REQUEST_TIMEOUT -> LlmTimeoutException(label)
            status in HTTP_BAD_REQUEST until HTTP_SERVER_ERROR -> LlmRequestRejectedException(label)
            else -> LlmServerException(label)
        }
    }

    private companion object {
        val HTTP_SUCCESS = 200..299
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_PAYMENT_REQUIRED = 402
        const val HTTP_FORBIDDEN = 403
        const val HTTP_REQUEST_TIMEOUT = 408
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500
        val HARD_QUOTA_MARKERS = listOf("Free quota exhausted", "AccessDenied.Unpurchased", "Arrearage")
        val QUOTA_MARKERS = HARD_QUOTA_MARKERS + "insufficient_quota"
    }
}
