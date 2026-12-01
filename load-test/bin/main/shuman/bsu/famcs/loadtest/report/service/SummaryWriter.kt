package shuman.bsu.famcs.loadtest.report.service

import shuman.bsu.famcs.loadtest.report.model.Percentiles
import shuman.bsu.famcs.loadtest.report.model.PhaseStats
import shuman.bsu.famcs.loadtest.run.model.StackInfo
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Пишет сводку прогона в Markdown (`summary.md`) и таблицу отрезков в CSV (`phases.csv`) для сравнения прогонов.
 * Все числа сводки — замер этого прогона; выводы и пометки «оценка» пишутся в отчёте, а не здесь.
 */
class SummaryWriter {
    /**
     * @param dir папка прогона.
     * @param simulation имя сценария.
     * @param startedAtMs старт нагрузки.
     * @param stack условия стека.
     * @param parameters параметры сценария для шапки (подпись → значение).
     * @param stats итоги отрезков.
     */
    fun write(
        dir: Path,
        simulation: String,
        startedAtMs: Long,
        stack: StackInfo,
        parameters: Map<String, String>,
        stats: List<PhaseStats>,
    ) {
        Files.writeString(dir.resolve("summary.md"), markdown(simulation, startedAtMs, stack, parameters, stats))
        Files.writeString(dir.resolve("phases.csv"), csv(stats))
    }

    /** Текст сводки. */
    private fun markdown(
        simulation: String,
        startedAtMs: Long,
        stack: StackInfo,
        parameters: Map<String, String>,
        stats: List<PhaseStats>,
    ): String = buildString {
        appendLine(
            "# Нагрузочный тест: $simulation${stack.label.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()}, ${TIME.format(
                Instant.ofEpochMilli(startedAtMs),
            )}",
        )
        appendLine()
        appendLine("Все числа — замер этого прогона. Времена — по ответам ANSWERED и NO_INFO, мс.")
        appendLine()
        appendLine("| Условие | Значение |")
        appendLine("|---|---|")
        appendLine("| Железо бота | ${stack.hardware} |")
        appendLine("| Модель | ${stack.llm} |")
        appendLine("| Лимиты провайдера в заглушке | ${stack.stubLimits} |")
        appendLine("| Версия бота | ${stack.ragRevision} |")
        appendLine("| Кэш поиска, записей (0 — выключен) | ${stack.searchCache} |")
        appendLine("| Наложения с настройками бота | ${stack.overlays} |")
        appendLine("| Питание Mac | ${stack.power} |")
        parameters.forEach { (key, value) -> appendLine("| $key | $value |") }
        appendLine()
        appendLine("## Отрезки")
        appendLine()
        appendLine(
            "| Нагрузка | Отправлено | Ответов/мин | p50 | p95 | p99 | Макс | ANSWERED | NO_INFO | OVERLOADED | Прочее | Очередь p50 / p95 |",
        )
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|")
        stats.forEach { s ->
            val other = s.statuses
                .filterKeys { it !in MAIN_STATUSES }
                .entries
                .joinToString(" ") { "${it.key} ${it.value}" }
                .ifEmpty { "—" }
            appendLine(
                "| ${s.phase.name} | ${s.sent} | ${num(s.throughputPerMinute)} | ${ms(s.latency.p50)} | ${ms(s.latency.p95)} | " +
                    "${ms(s.latency.p99)} | ${ms(s.latency.max)} | ${pct(s.share("ANSWERED"))} | ${pct(s.share("NO_INFO"))} | " +
                    "${pct(s.share("OVERLOADED"))} | $other | ${ms(s.queue.p50)} / ${ms(s.queue.p95)} |",
            )
        }
        appendLine()
        appendLine("## Этапы ответа (p50 / p95, мс) и ресурсы")
        appendLine()
        appendLine(
            "| Нагрузка | Поиск | Реранкер | Генерация | CPU бота, ср. / макс. % ядра | Память бота, макс. ГБ | Кэш поиска, попаданий |",
        )
        appendLine("|---|---|---|---|---|---|---|")
        stats.forEach { s ->
            appendLine(
                "| ${s.phase.name} | ${pair(s.search)} | ${pair(s.rerank)} | ${pair(s.generation)} | " +
                    "${num(s.botCpuAvgPercent)} / ${num(s.botCpuMaxPercent)} | ${num(s.botMemoryMaxBytes?.div(GIB))} | " +
                    "${s.cacheHitShare?.let(::pct) ?: "—"} |",
            )
        }
        appendLine()
        appendLine("## Вызовы модели в минуту (по моделям или ролям)")
        appendLine()
        appendLine("| Нагрузка | Вызовов/мин | Токенов/мин |")
        appendLine("|---|---|---|")
        stats.forEach { s ->
            appendLine("| ${s.phase.name} | ${perModel(s.llmCallsPerMinute)} | ${perModel(s.llmTokensPerMinute)} |")
        }
        appendLine()
        appendLine(
            "Файлы: `requests.csv` (каждый запрос), `samples.csv` (метрики раз в 5 с), `phases.csv`, `charts.html`, `gatling/index.html`.",
        )
    }

    /** Таблица отрезков для сравнения прогонов. */
    private fun csv(stats: List<PhaseStats>): String = buildString {
        appendLine(
            "phase,load,unit,sent,throughput_per_min,p50_ms,p95_ms,p99_ms,answered_share,no_info_share,overloaded_share," +
                "queue_p50_ms,queue_p95_ms,search_p50_ms,rerank_p50_ms,rerank_p95_ms,generation_p50_ms,bot_cpu_avg,bot_cpu_max,llm_calls_per_min",
        )
        stats.forEach { s ->
            appendLine(
                listOf(
                    csvText(s.phase.name),
                    s.phase.load,
                    s.phase.unit,
                    s.sent,
                    s.throughputPerMinute,
                    s.latency.p50,
                    s.latency.p95,
                    s.latency.p99,
                    s.share("ANSWERED"),
                    s.share("NO_INFO"),
                    s.share("OVERLOADED"),
                    s.queue.p50,
                    s.queue.p95,
                    s.search.p50,
                    s.rerank.p50,
                    s.rerank.p95,
                    s.generation.p50,
                    s.botCpuAvgPercent,
                    s.botCpuMaxPercent,
                    s.llmCallsPerMinute.values.sum(),
                ).joinToString(",") { it?.toString().orEmpty() },
            )
        }
    }

    /** Текст в кавычках по правилам CSV: в подписях отрезков есть десятичная запятая («0,1 вопр/с»). */
    private fun csvText(text: String) = "\"" + text.replace("\"", "\"\"") + "\""

    private fun ms(value: Long?) = value?.let { String.format(Locale.ROOT, "%,d", it).replace(',', ' ') } ?: "—"

    private fun pair(p: Percentiles) = "${ms(p.p50)} / ${ms(p.p95)}"

    private fun num(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f", it).replace('.', ',') } ?: "—"

    private fun pct(share: Double) = String.format(Locale.ROOT, "%.0f%%", share * PERCENT)

    private fun perModel(values: Map<String, Double>) =
        values.entries
            .sortedBy { it.key }
            .joinToString("; ") { "${it.key}: ${num(it.value)}" }
            .ifEmpty { "—" }

    private companion object {
        val MAIN_STATUSES = setOf("ANSWERED", "NO_INFO", "OVERLOADED")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of("Europe/Minsk"))
        const val GIB = 1024.0 * 1024 * 1024
        const val PERCENT = 100.0
    }
}
