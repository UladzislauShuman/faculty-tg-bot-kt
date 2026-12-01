package shuman.bsu.famcs.studio.metric

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.studio.metric.service.MetricRegistry
import shuman.bsu.famcs.studio.metric.service.MetricsCalculator
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MetricsCalculatorTest {
    private val mapper = JsonMapper()
    private val calculator = MetricsCalculator()

    private fun judged(
        id: Int,
        correct: String,
        status: String = "ANSWERED",
        scenario: String? = null,
        found: String = "0,90",
    ) = mapper.readTree(
        """{"id":$id,"scenario":${scenario?.let { "\"$it\"" } ?: "null"},"step":0,"question":"в$id","status":"$status","correct":"$correct",
           "grade":"${if (correct == "PASS") "CORRECT" else "WRONG"}","factsShare":"1,00","factsMissing":[],"needsReview":false,
           "faithful":"PASS","relevant":"PASS","found":"$found","pageHit":true}""",
    )

    private fun answer(
        id: Int,
        elapsed: Long,
        tokens: Int,
    ) = mapper.readTree("""{"id":$id,"model":"qwen3.8-flash","route":"RAG","tokensIn":$tokens,"tokensOut":10,"elapsedMs":$elapsed}""")

    @Test
    fun `доли, причины ошибок, время и токены по вопросам`() {
        val rows = listOf(
            judged(1, "PASS"),
            judged(2, "FAIL", found = "0,20"),
            judged(3, "FAIL", found = "0,90", scenario = "декан"),
            judged(4, "FAIL", status = "OVERLOADED", scenario = "декан"),
        )
        val answers = (1..4).associateWith { answer(it, it * 1000L, 1000 * it) }

        val questions = calculator.questions(rows, answers)
        val metrics = calculator.metrics(questions)

        assertEquals(listOf(null, "поиск", "генерация", "сбой"), questions.map { it.fault })
        assertEquals(0.25, metrics["correct"])
        assertEquals(0.5, metrics["correct_single"])
        assertEquals(0.0, metrics["correct_dialog"])
        assertEquals(0.25, metrics["failures"])
        assertEquals(2.0, metrics["latency_p50"])
        assertEquals(2500.0, metrics["tokens_in_per_question"])
        assertEquals(4.0, metrics["questions"])
    }

    @Test
    fun `без ответов бота метрики времени и токенов пустые`() {
        val metrics = calculator.metrics(calculator.questions(listOf(judged(1, "PASS")), emptyMap()))

        assertNull(metrics["latency_p50"])
        assertNull(metrics["tokens_in_per_question"])
        assertEquals(1.0, metrics["correct"])
    }

    @Test
    fun `каждая посчитанная метрика описана в реестре`() {
        val registry = MetricRegistry
            .fromYaml(javaClass.getResource("/metrics.yaml")!!.readText())
            .definitions
            .map { it.id }
            .toSet()
        val computed = calculator.metrics(calculator.questions(listOf(judged(1, "PASS")), mapOf(1 to answer(1, 1000, 100)))).keys

        assertEquals(computed, computed.intersect(registry), "нет описания: ${computed - registry}")
    }
}
