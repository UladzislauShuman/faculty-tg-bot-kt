package shuman.bsu.famcs.loadtest.run.service

import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Простой клиент HTTP-входа бота для разогрева: вопросы по одному, без Gatling. Тело запроса собирается Jackson,
 * чтобы кавычки и переводы строк в вопросе не ломали JSON (тот же сериализатор использует и сценарий Gatling).
 *
 * @param baseUrl адрес бота.
 * @param apiKey ключ HTTP-входа.
 * @param timeout сколько ждать ответа.
 */
class BotClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val timeout: Duration,
) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build()

    /**
     * Задаёт вопрос и возвращает статус бота.
     *
     * @throws IllegalStateException бот ответил не 200.
     */
    fun ask(
        userId: Long,
        text: String,
    ): String {
        val request = HttpRequest
            .newBuilder(URI.create("$baseUrl/api/v1/ask"))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("X-Api-Key", apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(body(userId, text)))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == HTTP_OK) { "Бот ответил HTTP ${response.statusCode()} на вопрос разогрева" }
        return JSON.readTree(response.body()).path("status").asText()
    }

    companion object {
        private const val HTTP_OK = 200
        private const val CONNECT_TIMEOUT_SECONDS = 5L
        private val JSON = ObjectMapper()

        /** Тело `POST /api/v1/ask`. */
        fun body(
            userId: Long,
            text: String,
        ): String = JSON.writeValueAsString(mapOf("userId" to userId, "text" to text))
    }
}
