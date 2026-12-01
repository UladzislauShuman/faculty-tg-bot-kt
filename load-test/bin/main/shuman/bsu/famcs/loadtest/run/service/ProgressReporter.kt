package shuman.bsu.famcs.loadtest.run.service

import shuman.bsu.famcs.loadtest.metrics.service.MetricsSampler
import shuman.bsu.famcs.loadtest.record.service.RequestRecorder
import java.time.Clock
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Раз в `progress-interval` печатает строку прогресса: сколько прошло из сколько, сколько осталось, ответы по статусам,
 * сколько вопросов бот обрабатывает и сколько ждут в очереди. Прогон идёт десятки минут, и автору нужно видеть, что он жив.
 *
 * @param simulation имя сценария.
 * @param total плановая длина нагрузки (без дожидания последних ответов).
 * @param interval период печати.
 * @param recorder записи запросов.
 * @param sampler снятые метрики.
 * @param clock часы.
 */
class ProgressReporter(
    private val simulation: String,
    private val total: Duration,
    private val interval: Duration,
    private val recorder: RequestRecorder,
    private val sampler: MetricsSampler,
    private val clock: Clock,
) : AutoCloseable {
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "load-progress").apply { isDaemon = true } }
    private var startedAtMs = 0L

    /** Начинает печать от текущего момента. */
    fun start() {
        startedAtMs = clock.millis()
        executor.scheduleAtFixedRate(::print, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS)
    }

    override fun close() {
        executor.shutdownNow()
    }

    /** Одна строка прогресса. */
    private fun print() {
        val elapsed = Duration.ofMillis(clock.millis() - startedAtMs)
        val left = (total - elapsed).coerceAtLeast(Duration.ZERO)
        val records = recorder.snapshot()
        val statuses = records.groupingBy { it.botStatus ?: "без статуса" }.eachCount().entries.joinToString(
            ", ",
        ) { "${it.key} ${it.value}" }
        val inUse = sampler.latest("bot_queue_in_use")?.toInt() ?: "?"
        val waiting = sampler.latest("bot_queue_waiting")?.toInt() ?: "?"
        val percent = if (total.isZero) 100 else (elapsed.toMillis() * PERCENT / total.toMillis()).toInt().coerceAtMost(PERCENT)
        println(
            "[${TIME.format(LocalTime.now(clock.withZone(ZONE)))}] $simulation: ${human(elapsed)} из ${human(total)} ($percent%), " +
                "осталось ≈ ${human(left)}; ответов ${records.size} ($statuses); бот обрабатывает $inUse, в очереди $waiting",
        )
    }

    /** «3 мин 20 с». */
    private fun human(duration: Duration) = "${duration.toMinutes()} мин ${duration.toSecondsPart()} с"

    private companion object {
        const val PERCENT = 100
        val ZONE: ZoneId = ZoneId.of("Europe/Minsk")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
