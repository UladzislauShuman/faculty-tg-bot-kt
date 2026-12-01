package shuman.bsu.famcs.loadtest.metrics

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.loadtest.metrics.service.DockerStatsReader
import shuman.bsu.famcs.loadtest.metrics.service.PrometheusTextParser
import kotlin.test.assertEquals

/** Разбор метрик: текст Prometheus и вывод docker stats. */
class MetricsParsingTest {
    @Test
    fun `из текста Prometheus берутся нужные метрики с метками`() {
        val text = """
            # HELP bot_stage_seconds Время этапа
            # TYPE bot_stage_seconds summary
            bot_stage_seconds_count{application="rag",stage="handle.rag"} 12.0
            bot_stage_seconds_sum{application="rag",stage="handle.rag"} 98.5
            bot_queue_waiting 3.0
            jvm_threads_live_threads 40.0
        """.trimIndent()

        val samples = PrometheusTextParser().parse(text, "bot", 1_000, listOf("bot_stage_seconds", "bot_queue"))

        assertEquals(3, samples.size)
        val sum = samples.single { it.name == "bot_stage_seconds_sum" }
        assertEquals(98.5, sum.value)
        assertEquals("handle.rag", sum.labels["stage"])
        assertEquals(3.0, samples.single { it.name == "bot_queue_waiting" }.value)
    }

    @Test
    fun `docker stats - CPU в процентах ядра и память в байтах только своих контейнеров`() {
        val output = """
            {"Name":"ragload-bot-1","CPUPerc":"312.45%","MemUsage":"3.5GiB / 8GiB"}
            {"Name":"ragtest6-qdrant-1","CPUPerc":"1.00%","MemUsage":"100MiB / 15GiB"}
        """.trimIndent()

        val samples = DockerStatsReader("ragload-").parse(output, 1_000)

        assertEquals(2, samples.size)
        assertEquals(312.45, samples.single { it.name == "cpu_percent" }.value)
        assertEquals(3.5 * 1024 * 1024 * 1024, samples.single { it.name == "memory_bytes" }.value)
    }

    @Test
    fun `размеры docker в байтах`() {
        val reader = DockerStatsReader("x")

        assertEquals(512.0 * 1024 * 1024, reader.bytes("512MiB"))
        assertEquals(800_000.0, reader.bytes("800kB"))
        assertEquals(10.0, reader.bytes("10B"))
    }
}
