package shuman.bsu.famcs.rag.knowledge.rerank

import com.sun.net.httpserver.HttpServer
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.rerank.exception.RerankerUnavailableException
import shuman.bsu.famcs.rag.knowledge.rerank.implementation.QwenReranker
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Внешний реранкер на поддельном сервере: формат запроса, порядок оценок, повтор при временных сбоях, отказ без запасного. */
class QwenRerankerTest {
    private var server: HttpServer? = null
    private val bodies = CopyOnWriteArrayList<String>()
    private val authHeaders = CopyOnWriteArrayList<String>()

    /**
     * Поднимает сервер, который отвечает по очереди заданными кодами и телами.
     *
     * @param replies пары «код ответа — тело»; последний повторяется.
     */
    private fun reranker(vararg replies: Pair<Int, String>): QwenReranker {
        var call = 0
        val http = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        http.createContext("/rerank") { exchange ->
            bodies += exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
            authHeaders += exchange.requestHeaders.getFirst("Authorization").orEmpty()
            val (status, body) = replies[minOf(call++, replies.lastIndex)]
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        server = http
        val remote = KnowledgeProperties.RemoteReranker(
            url = "http://localhost:${http.address.port}/rerank",
            model = "qwen3-rerank",
            apiKey = "test-key",
            timeout = Duration.ofSeconds(5),
            retries = 1,
            retryBackoff = Duration.ofMillis(10),
            maxDocumentChars = 8000,
        )
        return QwenReranker(HttpClient.newHttpClient(), remote, JsonMapper(), SimpleMeterRegistry())
    }

    @AfterEach
    fun stop() {
        server?.stop(0)
    }

    @Test
    fun `оценки раскладываются по исходному порядку разделов, раздел без оценки получает 0`() = runBlocking {
        val ok = """{"output":{"results":[{"index":2,"relevance_score":0.9},{"index":0,"relevance_score":0.4}]},""" +
            """"usage":{"total_tokens":120}}"""
        val scores = reranker(200 to ok).score("кто декан?", listOf("a", "b", "c"))

        assertEquals(listOf(0.4, 0.0, 0.9), scores)
        assertTrue("\"model\":\"qwen3-rerank\"" in bodies.single())
        assertTrue("\"query\":\"кто декан?\"" in bodies.single())
        assertTrue("\"documents\":[\"a\",\"b\",\"c\"]" in bodies.single())
        assertEquals("Bearer test-key", authHeaders.single())
    }

    @Test
    fun `понимается и OpenAI-совместимый ответ с results в корне`() = runBlocking {
        val ok = """{"results":[{"index":1,"relevance_score":0.7}]}"""

        assertEquals(listOf(0.0, 0.7), reranker(200 to ok).score("q", listOf("a", "b")))
    }

    @Test
    fun `временный сбой повторяется, второй ответ принимается`() = runBlocking {
        val ok = """{"output":{"results":[{"index":0,"relevance_score":0.5}]}}"""

        assertEquals(listOf(0.5), reranker(503 to "busy", 200 to ok).score("q", listOf("a")))
        assertEquals(2, bodies.size)
    }

    @Test
    fun `отказ ключа не повторяется и даёт RerankerUnavailableException`() {
        val reranker = reranker(401 to "bad key")

        assertFailsWith<RerankerUnavailableException> { runBlocking { reranker.score("q", listOf("a")) } }
        assertEquals(1, bodies.size)
    }

    @Test
    fun `постоянный лимит частоты - после повтора RerankerUnavailableException, запасного нет`() {
        val reranker = reranker(429 to "too many")

        assertFailsWith<RerankerUnavailableException> { runBlocking { reranker.score("q", listOf("a")) } }
        assertEquals(2, bodies.size)
    }

    @Test
    fun `пустой список разделов не вызывает API`() = runBlocking {
        assertEquals(emptyList(), reranker(200 to "{}").score("q", emptyList()))
        assertEquals(0, bodies.size)
    }
}
