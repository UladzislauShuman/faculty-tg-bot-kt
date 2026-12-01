package shuman.bsu.famcs.loadtest.report.service

import shuman.bsu.famcs.loadtest.metrics.model.MetricSample
import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import shuman.bsu.famcs.loadtest.report.model.Percentiles
import shuman.bsu.famcs.loadtest.report.model.PhaseStats
import shuman.bsu.famcs.loadtest.run.model.Phase

/**
 * Считает итог каждого отрезка прогона по записям запросов и снятым метрикам.
 * Времена — по вопросам, отправленным в отрезке; пропускная способность — по ответам, пришедшим в отрезке:
 * так ступень, на которой очередь копится, не получает чужих ответов в задержку и не теряет свои в пропускной способности.
 * Счётчики (вызовы модели, кэш) — разность значений на границах отрезка.
 */
class PhaseStatsCalculator {
    /**
     * @param phases отрезки прогона.
     * @param loadStartMs момент старта нагрузки, мс Unix: от него отсчитываются отрезки.
     * @param records итоги запросов.
     * @param samples снятые метрики.
     */
    fun calculate(
        phases: List<Phase>,
        loadStartMs: Long,
        records: List<RequestRecord>,
        samples: List<MetricSample>,
    ): List<PhaseStats> = phases.map { phase ->
        val from = loadStartMs + phase.start.toMillis()
        val to = loadStartMs + phase.end.toMillis()
        val sent = records.filter { it.sentAtMs in from until to }
        val answered = sent.filter { it.answered }
        val minutes = phase.duration.toMillis() / MS_PER_MINUTE
        val botCpu = samples.filter { it.isBotContainer() && it.name == "cpu_percent" && it.atMs in from..to }.map { it.value }
        PhaseStats(
            phase = phase,
            sent = sent.size,
            statuses = sent.groupingBy { it.statusKey() }.eachCount(),
            throughputPerMinute = records.count { it.answered && it.completedAtMs in from until to } / minutes,
            latency = Percentiles.of(answered.map { it.latencyMs }),
            queue = Percentiles.of(answered.mapNotNull { it.queueMs }),
            search = Percentiles.of(answered.mapNotNull { it.searchMs }),
            rerank = Percentiles.of(answered.mapNotNull { it.rerankMs }),
            generation = Percentiles.of(answered.mapNotNull { it.generationMs }),
            botCpuAvgPercent = botCpu.takeIf { it.isNotEmpty() }?.average(),
            botCpuMaxPercent = botCpu.maxOrNull(),
            botMemoryMaxBytes = samples
                .filter {
                    it.isBotContainer() && it.name == "memory_bytes" && it.atMs in from..to
                }.maxOfOrNull { it.value },
            llmCallsPerMinute = llmPerMinute(samples, from, to, minutes, tokens = false),
            llmTokensPerMinute = llmPerMinute(samples, from, to, minutes, tokens = true),
            cacheHitShare = cacheHitShare(samples, from, to),
        )
    }

    /**
     * Вызовы или токены модели в минуту. Заглушка знает модель (`stub_calls_total`, `stub_tokens_total`);
     * с настоящей моделью есть только счётчики бота по ролям (`llm_calls_total`, `llm_tokens_total`).
     */
    private fun llmPerMinute(
        samples: List<MetricSample>,
        from: Long,
        to: Long,
        minutes: Double,
        tokens: Boolean,
    ): Map<String, Double> {
        val stubName = if (tokens) "stub_tokens_total" else "stub_calls_total"
        val botName = if (tokens) "llm_tokens_total" else "llm_calls_total"
        val fromStub = samples.any { it.source == "stub" && it.name == stubName }
        val deltas = if (fromStub) {
            counterDeltas(samples, "stub", stubName, from, to) { tokens || it["outcome"] == "success" }
                .entries
                .groupBy({ it.key["model"].orEmpty() }, { it.value })
        } else {
            counterDeltas(samples, "bot", botName, from, to) { tokens || it["outcome"] == "success" }
                .entries
                .groupBy({ "роль ${it.key["role"].orEmpty()}" }, { it.value })
        }
        return deltas.mapValues { it.value.sum() / minutes }.filterValues { it > 0 }
    }

    /** Доля попаданий в кэш поиска за отрезок. */
    private fun cacheHitShare(
        samples: List<MetricSample>,
        from: Long,
        to: Long,
    ): Double? {
        val deltas = counterDeltas(samples, "bot", "retrieval_cache_total", from, to) { true }
        val hits = deltas.filterKeys { it["outcome"] == "hit" }.values.sum()
        val total = deltas.values.sum()
        return if (total > 0) hits / total else null
    }

    /**
     * Прирост счётчика за отрезок по каждому набору меток: значение в последнем снятии не позже конца
     * минус значение в последнем снятии не позже начала (или в первом снятии, если раньше начала снятий не было).
     */
    private fun counterDeltas(
        samples: List<MetricSample>,
        source: String,
        name: String,
        from: Long,
        to: Long,
        labelFilter: (Map<String, String>) -> Boolean,
    ): Map<Map<String, String>, Double> {
        // Micrometer создаёт счётчик при первом увеличении: ряд, которого нет в снятии источника до начала отрезка, тогда был нулём.
        val sourceSampledBefore = samples.any { it.source == source && it.atMs <= from }
        val series = samples.filter { it.source == source && it.name == name && labelFilter(it.labels) }.groupBy { it.labels }
        return series.mapValues { (_, points) ->
            val sorted = points.sortedBy { it.atMs }
            val end = sorted.lastOrNull { it.atMs <= to }?.value ?: return@mapValues 0.0
            val start = sorted.lastOrNull { it.atMs <= from }?.value ?: if (sourceSampledBefore) 0.0 else sorted.first().value
            (end - start).coerceAtLeast(0.0)
        }
    }

    /** Статус для сводки: статус бота, код HTTP без статуса или «нет ответа». */
    private fun RequestRecord.statusKey(): String = botStatus ?: httpStatus?.let { "HTTP_$it" } ?: "NO_RESPONSE"

    /** Контейнер бота в docker stats (`ragload-bot-1`). */
    private fun MetricSample.isBotContainer(): Boolean = source == "docker" && labels["container"].orEmpty().contains("-bot-")

    private companion object {
        const val MS_PER_MINUTE = 60_000.0
    }
}
