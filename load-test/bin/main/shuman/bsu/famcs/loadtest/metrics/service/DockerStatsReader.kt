package shuman.bsu.famcs.loadtest.metrics.service

import com.fasterxml.jackson.databind.ObjectMapper
import shuman.bsu.famcs.loadtest.metrics.model.MetricSample
import java.util.concurrent.TimeUnit

/**
 * CPU и память контейнеров через `docker stats --no-stream`. CPU в процентах одного ядра (400% = 4 ядра заняты полностью),
 * память в байтах. Отдельный Prometheus с cAdvisor для этого не нужен: снимок раз в 5 с достаточно точен для графика.
 *
 * @param containerPrefix какие контейнеры брать (начало имени).
 */
class DockerStatsReader(
    private val containerPrefix: String,
) {
    private val json = ObjectMapper()

    /**
     * @param atMs время снятия.
     * @return CPU и память каждого подходящего контейнера; пусто, если docker недоступен.
     */
    fun read(atMs: Long): List<MetricSample> {
        val process = ProcessBuilder("docker", "stats", "--no-stream", "--format", "{{json .}}").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) return emptyList()
        return parse(output, atMs)
    }

    /** Разбирает вывод `docker stats --format '{{json .}}'`: строка JSON на контейнер. */
    internal fun parse(
        output: String,
        atMs: Long,
    ): List<MetricSample> = output
        .lineSequence()
        .filter { it.startsWith("{") }
        .flatMap { line ->
            val node = json.readTree(line)
            val container = node.path("Name").asText()
            if (!container.startsWith(containerPrefix)) return@flatMap emptySequence()
            val labels = mapOf("container" to container)
            sequenceOf(
                MetricSample(
                    atMs,
                    SOURCE,
                    "cpu_percent",
                    labels,
                    node
                        .path("CPUPerc")
                        .asText()
                        .removeSuffix("%")
                        .toDoubleOrNull() ?: 0.0,
                ),
                MetricSample(
                    atMs,
                    SOURCE,
                    "memory_bytes",
                    labels,
                    bytes(
                        node
                            .path("MemUsage")
                            .asText()
                            .substringBefore("/")
                            .trim(),
                    ),
                ),
            )
        }.toList()

    /** Размер вида `1.23GiB`, `512MiB`, `800kB` в байтах. */
    internal fun bytes(text: String): Double {
        val match = SIZE.matchEntire(text) ?: return 0.0
        val (number, unit) = match.destructured
        return number.toDouble() * (UNITS[unit] ?: 1.0)
    }

    private companion object {
        const val SOURCE = "docker"
        const val TIMEOUT_SECONDS = 20L
        val SIZE = Regex("""([0-9.]+)\s*([A-Za-z]*)""")
        val UNITS = mapOf(
            "B" to 1.0,
            "KiB" to 1024.0,
            "MiB" to 1024.0 * 1024,
            "GiB" to 1024.0 * 1024 * 1024,
            "kB" to 1e3,
            "MB" to 1e6,
            "GB" to 1e9,
        )
    }
}
