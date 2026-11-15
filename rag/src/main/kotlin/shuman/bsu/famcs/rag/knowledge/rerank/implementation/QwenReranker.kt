package shuman.bsu.famcs.rag.knowledge.rerank.implementation

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import shuman.bsu.famcs.rag.knowledge.rerank.exception.RerankerUnavailableException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toKotlinDuration

private val log = KotlinLogging.logger {}

/**
 * Реранкер через API Alibaba Model Studio (`qwen3-rerank`): вопрос и разделы уходят провайдеру, он возвращает оценку
 * релевантности каждого раздела от 0 до 1.
 *
 * Зачем внешний: кросс-энкодер на процессоре занимал 4–8 с из ≈ 12 с ответа и ограничивал сервер ≈ 20 ответами в минуту
 * (нагрузочный тест 2026-11-11). Запасного локального нет: если API недоступен и после повтора, бросается
 * [RerankerUnavailableException], и человек получает «сервис недоступен» (решение автора 2026-11-13).
 *
 * Формат запроса — родной у DashScope: `model`, `input.query`, `input.documents`, `parameters.top_n`. Ответ читается
 * из `output.results` (поля `index`, `relevance_score`); на всякий случай понимается и OpenAI-совместимый вид (`results` в корне).
 * Тексты разделов и вопрос в журнал не пишутся.
 *
 * @property client HTTP-клиент.
 * @property remote адрес, модель, ключ, таймаут и повтор.
 * @property mapper JSON.
 * @property meters метрики: вызовы по исходу и токены.
 */
class QwenReranker(
    private val client: HttpClient,
    private val remote: KnowledgeProperties.RemoteReranker,
    private val mapper: JsonMapper,
    private val meters: MeterRegistry,
) : Reranker {
    override suspend fun score(
        query: String,
        passages: List<String>,
    ): List<Double> {
        if (passages.isEmpty()) return emptyList()
        val body = requestBody(query, passages)
        var lastError: Throwable? = null
        repeat(1 + remote.retries) { attempt ->
            if (attempt > 0) delay(remote.retryBackoff.toKotlinDuration())
            try {
                val response = client.sendAsync(request(body), HttpResponse.BodyHandlers.ofString()).await()
                when {
                    response.statusCode() in OK -> {
                        return parse(response.body(), passages.size).also { record("success") }
                    }

                    // 429 и 5xx — временные: можно повторить. Остальное (ключ, неверный запрос) повтор не исправит.
                    response.statusCode() == TOO_MANY_REQUESTS || response.statusCode() >= SERVER_ERROR -> {
                        lastError = IOException("HTTP ${response.statusCode()}")
                    }

                    else -> {
                        record("rejected")
                        throw RerankerUnavailableException("Реранкер отклонил запрос: HTTP ${response.statusCode()}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RerankerUnavailableException) {
                throw e
            } catch (e: HttpTimeoutException) {
                lastError = e
            } catch (e: IOException) {
                lastError = e
            }
            val error = lastError
            log.warn { "Реранкер, попытка ${attempt + 1} из ${1 + remote.retries}: ${error.javaClass.simpleName} ${error.message}" }
        }
        record("unavailable")
        throw RerankerUnavailableException("Внешний реранкер недоступен: ${lastError?.message}", lastError)
    }

    /**
     * Тело запроса в формате DashScope. Длинные разделы обрезаются до предела провайдера на документ.
     *
     * @param query вопрос.
     * @param passages тексты разделов.
     */
    private fun requestBody(
        query: String,
        passages: List<String>,
    ): String = mapper.writeValueAsString(
        mapOf(
            "model" to remote.model,
            "input" to mapOf("query" to query, "documents" to passages.map { it.take(remote.maxDocumentChars) }),
            "parameters" to mapOf("top_n" to passages.size, "return_documents" to false),
        ),
    )

    /**
     * HTTP-запрос с ключом и таймаутом.
     *
     * @param body тело в JSON.
     */
    private fun request(body: String): HttpRequest = HttpRequest
        .newBuilder(URI.create(remote.url))
        .timeout(remote.timeout)
        .header("Authorization", "Bearer ${remote.apiKey}")
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build()

    /**
     * Раскладывает оценки по исходному порядку разделов. Раздел без оценки получает 0: провайдер вернул не всё — значит,
     * счёл его нерелевантным.
     *
     * @param json тело ответа.
     * @param size сколько разделов отправляли.
     */
    internal fun parse(
        json: String,
        size: Int,
    ): List<Double> {
        val root = mapper.readTree(json)
        val results = root.path("output").path("results").takeUnless { it.isMissingNode }
            ?: root.path("results").takeUnless { it.isMissingNode }
            ?: throw RerankerUnavailableException("Реранкер вернул ответ без results")
        val scores = DoubleArray(size)
        for (item: JsonNode in results) {
            val index = item.path("index").asInt(-1)
            if (index in 0 until size) scores[index] = item.path("relevance_score").asDouble(0.0)
        }
        val tokens = root.path("usage").path("total_tokens").asLong(0)
        if (tokens > 0) meters.counter("rerank.tokens", "provider", "qwen").increment(tokens.toDouble())
        return scores.toList()
    }

    /**
     * Считает вызов в метрике по исходу.
     *
     * @param outcome `success`, `rejected` или `unavailable`.
     */
    private fun record(outcome: String) {
        meters.counter("rerank.calls", "provider", "qwen", "outcome", outcome).increment()
    }

    private companion object {
        val OK = 200..299
        const val TOO_MANY_REQUESTS = 429
        const val SERVER_ERROR = 500
    }
}
