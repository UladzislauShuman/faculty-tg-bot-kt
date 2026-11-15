package shuman.bsu.famcs.loadtest.report

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.loadtest.metrics.model.MetricSample
import shuman.bsu.famcs.loadtest.question.model.QuestionKind
import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import shuman.bsu.famcs.loadtest.report.model.Percentiles
import shuman.bsu.famcs.loadtest.report.service.PhaseStatsCalculator
import shuman.bsu.famcs.loadtest.run.model.Phase
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Сводка по отрезкам: распределение запросов, статусы, пропускная способность, перцентили, счётчики. */
class PhaseStatsCalculatorTest {
    private val start = 1_000_000L
    private val minute = 60_000L
    private val phases = listOf(
        Phase("1 польз.", Duration.ZERO, Duration.ofMinutes(1), 1.0, "польз."),
        Phase("2 польз.", Duration.ofMinutes(1), Duration.ofMinutes(1), 2.0, "польз."),
    )

    private fun record(
        sentAt: Long,
        latency: Long,
        status: String?,
        queue: Long? = 0,
        httpStatus: Int? = 200,
    ) = RequestRecord(
        sentAt,
        1,
        QuestionKind.UNIQUE,
        1,
        httpStatus,
        status,
        latency,
        latency,
        queue,
        100,
        500,
        1_000,
        "RAG",
        5000,
        100,
    )

    @Test
    fun `запрос относится к отрезку отправки, ответ - к отрезку прихода`() {
        val records = listOf(
            record(start + 1_000, 10_000, "ANSWERED"),
            // Отправлен в первом отрезке, пришёл во втором.
            record(start + 55_000, 20_000, "NO_INFO"),
            record(start + minute + 1_000, 1_000, "OVERLOADED"),
            record(start + minute + 2_000, 5_000, null, httpStatus = 500),
            record(start + minute + 3_000, 200_000, null, httpStatus = null),
        )

        val (first, second) = PhaseStatsCalculator().calculate(phases, start, records, emptyList())

        assertEquals(2, first.sent)
        assertEquals(1.0, first.throughputPerMinute)
        assertEquals(1.0, second.throughputPerMinute)
        assertEquals(20_000, first.latency.p95)
        assertEquals(mapOf("OVERLOADED" to 1, "HTTP_500" to 1, "NO_RESPONSE" to 1), second.statuses)
        assertEquals(1.0 / 3, second.share("OVERLOADED"))
        assertNull(second.latency.p50, "у отрезка без ответов по существу перцентилей нет")
    }

    @Test
    fun `вызовы модели в минуту - прирост счётчика заглушки по моделям, только успешные`() {
        fun calls(
            at: Long,
            model: String,
            outcome: String,
            value: Double,
        ) = MetricSample(at, "stub", "stub_calls_total", mapOf("model" to model, "role" to "generator", "outcome" to outcome), value)
        val samples = listOf(
            calls(start, "flash", "success", 10.0),
            calls(start + minute, "flash", "success", 40.0),
            calls(start + 2 * minute, "flash", "success", 100.0),
            calls(start, "flash", "rpm_exceeded", 0.0),
            calls(start + 2 * minute, "flash", "rpm_exceeded", 50.0),
            MetricSample(start + 30_000, "bot", "retrieval_cache_total", mapOf("outcome" to "hit"), 0.0),
            MetricSample(start + 30_000, "bot", "retrieval_cache_total", mapOf("outcome" to "miss"), 0.0),
            MetricSample(start + 90_000, "bot", "retrieval_cache_total", mapOf("outcome" to "hit"), 3.0),
            MetricSample(start + 90_000, "bot", "retrieval_cache_total", mapOf("outcome" to "miss"), 1.0),
        )

        val (first, second) = PhaseStatsCalculator().calculate(phases, start, emptyList(), samples)

        assertEquals(mapOf("flash" to 30.0), first.llmCallsPerMinute)
        assertEquals(mapOf("flash" to 60.0), second.llmCallsPerMinute)
        assertEquals(0.75, second.cacheHitShare)
    }

    @Test
    fun `роли одной модели и оба направления токенов складываются, ряд с середины прогона считается от нуля`() {
        fun stub(
            at: Long,
            name: String,
            labels: Map<String, String>,
            value: Double,
        ) = MetricSample(at, "stub", name, labels, value)
        val classifier = mapOf("model" to "fast", "role" to "classifier", "outcome" to "success")
        val rewriter = mapOf("model" to "fast", "role" to "rewriter", "outcome" to "success")
        val input = mapOf("model" to "fast", "direction" to "input")
        val output = mapOf("model" to "fast", "direction" to "output")
        val samples = listOf(
            stub(start, "stub_calls_total", classifier, 0.0),
            stub(start, "stub_tokens_total", input, 0.0),
            stub(start, "stub_tokens_total", output, 0.0),
            stub(start + minute, "stub_calls_total", classifier, 10.0),
            // Переписчик появился посреди отрезка: первое значение уже 5, а до начала отрезка ряда не было.
            stub(start + minute, "stub_calls_total", rewriter, 5.0),
            stub(start + minute, "stub_tokens_total", input, 1000.0),
            stub(start + minute, "stub_tokens_total", output, 100.0),
        )

        val first = PhaseStatsCalculator().calculate(phases.take(1), start, emptyList(), samples).single()

        assertEquals(mapOf("fast" to 15.0), first.llmCallsPerMinute)
        assertEquals(mapOf("fast" to 1100.0), first.llmTokensPerMinute)
    }

    @Test
    fun `перцентили по ближайшему рангу`() {
        val p = Percentiles.of((1L..100L).toList().shuffled())

        assertEquals(50, p.p50)
        assertEquals(95, p.p95)
        assertEquals(99, p.p99)
        assertEquals(100, p.max)
        assertNull(Percentiles.of(emptyList()).p50)
    }
}
