package shuman.bsu.famcs.llmstub.completion.controller

import org.springframework.beans.factory.annotation.Value
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.time.Duration

/** Имитирует внешний HTTP-реранкер DashScope для замеров пропускной способности. */
@RestController
class DashScopeRerankController(
    @Value("\${stub.rerank-delay}") private val delay: Duration,
) {
    /** Возвращает оценки в порядке входных документов после заданной задержки. */
    @PostMapping("/api/v1/services/rerank/text-rerank/text-rerank")
    fun rerank(
        @RequestBody request: JsonNode,
    ): Map<String, Any> {
        val documents = request.path("input").path("documents")
        val topN = request.path("parameters").path("top_n").asInt(documents.size())
        Thread.sleep(delay)
        val results = documents.take(topN).mapIndexed { index, _ ->
            mapOf("index" to index, "relevance_score" to 1.0 / (index + 1))
        }
        return mapOf("output" to mapOf("results" to results))
    }
}
