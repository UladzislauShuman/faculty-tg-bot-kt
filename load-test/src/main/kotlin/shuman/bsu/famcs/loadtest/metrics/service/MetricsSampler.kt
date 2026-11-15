package shuman.bsu.famcs.loadtest.metrics.service

import shuman.bsu.famcs.loadtest.configuration.properties.LoadTestProperties
import shuman.bsu.famcs.loadtest.metrics.model.MetricSample
import java.io.BufferedWriter
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Во время прогона раз в `sampling.interval` снимает метрики бота и заглушки (`/actuator/prometheus`) и `docker stats`,
 * пишет их в `samples.csv` и держит в памяти для сводки. Один поток: снятия не накладываются друг на друга.
 * Сбой одного источника (бот перезапускается, docker занят) не останавливает остальные.
 *
 * @param sampling что и как часто снимать.
 * @param file путь к `samples.csv`.
 * @param clock часы.
 */
class MetricsSampler(
    private val sampling: LoadTestProperties.Sampling,
    file: Path,
    private val clock: Clock,
) : AutoCloseable {
    private val writer: BufferedWriter = Files.newBufferedWriter(file)
    private val samples = mutableListOf<MetricSample>()
    private val lock = Any()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(HTTP_TIMEOUT_SECONDS)).build()
    private val parser = PrometheusTextParser()
    private val docker = DockerStatsReader(sampling.containerPrefix)
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor {
        Thread(it, "metrics-sampler").apply {
            isDaemon =
                true
        }
    }

    init {
        writer.write("at_ms,source,name,labels,value")
        writer.newLine()
    }

    /** Запускает снятие: первое сразу, дальше с интервалом. */
    fun start() {
        executor.scheduleWithFixedDelay(::sampleSafely, 0, sampling.interval.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** Последнее снятое значение метрики бота (сумма по меткам) — для строки прогресса. */
    fun latest(name: String): Double? = synchronized(lock) {
        val last = samples.lastOrNull { it.name == name }?.atMs ?: return null
        samples.filter { it.name == name && it.atMs == last }.sumOf { it.value }
    }

    /** Снимок всех значений. */
    fun snapshot(): List<MetricSample> = synchronized(lock) { samples.toList() }

    /** Останавливает снятие и делает последний снимок: сводке нужны значения счётчиков на конец прогона. */
    override fun close() {
        executor.shutdown()
        executor.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS)
        sampleSafely()
        synchronized(lock) { writer.close() }
    }

    /** Одно снятие всех источников. Ошибка источника печатается и не прерывает расписание. */
    private fun sampleSafely() {
        val now = clock.millis()
        val taken = buildList {
            addAll(scrape(sampling.botMetricsUrl, "bot", now))
            addAll(scrape(sampling.stubMetricsUrl, "stub", now))
            addAll(runCatching { docker.read(now) }.getOrElse { emptyList() })
        }
        synchronized(lock) {
            samples += taken
            taken.forEach { writer.write(it.toCsv()).also { writer.newLine() } }
            writer.flush()
        }
    }

    /** Метрики одного источника Prometheus; недоступный источник даёт пустой список. */
    private fun scrape(
        url: String,
        source: String,
        atMs: Long,
    ): List<MetricSample> = runCatching {
        val request = HttpRequest
            .newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(HTTP_TIMEOUT_SECONDS))
            .GET()
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == HTTP_OK) parser.parse(response.body(), source, atMs, sampling.metricPrefixes) else emptyList()
    }.getOrElse { emptyList() }

    /** Строка CSV; метки — `ключ=значение;…`. */
    private fun MetricSample.toCsv(): String =
        listOf(atMs, source, name, labels.entries.joinToString(";") { "${it.key}=${it.value}" }, value).joinToString(",")

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_TIMEOUT_SECONDS = 5L
        const val SHUTDOWN_SECONDS = 30L
    }
}
