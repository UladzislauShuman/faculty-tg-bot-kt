package shuman.bsu.famcs.loadtest.report.service

import shuman.bsu.famcs.loadtest.metrics.model.MetricSample
import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import shuman.bsu.famcs.loadtest.report.model.PhaseRow
import shuman.bsu.famcs.loadtest.report.model.PhaseStats
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Графики прогона в одном HTML-файле без внешних библиотек (`charts.html`): задержка и пропускная способность по отрезкам
 * (точка насыщения) и ход прогона во времени (ответы, очередь, CPU). Каждый график — одна ось Y; подсказка у каждой точки.
 * Цвета — эталонная палитра скилла dataviz: синий — p50 и ответы, оранжевый — p95 и отказы; цель — пунктир.
 */
class ChartWriter {
    /** Линия графика: подпись и точки (x, y). */
    private class Series(
        val name: String,
        val color: String,
        val points: List<Pair<Double, Double>>,
        val line: Boolean = true,
        val dashed: Boolean = false,
    )

    /**
     * @param dir папка прогона.
     * @param title заголовок страницы.
     * @param stats итоги отрезков.
     * @param records итоги запросов.
     * @param samples снятые метрики.
     * @param loadStartMs старт нагрузки: ось времени считается от него.
     * @param targetP95Ms цель p95 для пунктирной линии.
     */
    fun write(
        dir: Path,
        title: String,
        stats: List<PhaseStats>,
        records: List<RequestRecord>,
        samples: List<MetricSample>,
        loadStartMs: Long,
        targetP95Ms: Long,
    ) {
        val labels = stats.map { it.phase.name }
        val x = stats.indices.map { it.toDouble() }
        val charts = listOf(
            chart(
                "Время ответа по отрезкам, с",
                labels,
                listOf(
                    Series("p50", BLUE, x.zip(stats.map { (it.latency.p50 ?: 0) / MS })),
                    Series("p95", ORANGE, x.zip(stats.map { (it.latency.p95 ?: 0) / MS })),
                    Series("цель p95", MUTED, x.zip(stats.map { targetP95Ms / MS }), dashed = true),
                ),
            ),
            chart(
                "Пропускная способность: ответов в минуту",
                labels,
                listOf(Series("ответов/мин", BLUE, x.zip(stats.map { it.throughputPerMinute }))),
            ),
            chart(
                "Доля отказов «перегрузка», %",
                labels,
                listOf(
                    Series(
                        "OVERLOADED",
                        ORANGE,
                        x.zip(
                            stats.map {
                                it.share("OVERLOADED") *
                                    PERCENT
                            },
                        ),
                    ),
                ),
            ),
            chart(
                "Каждый вопрос: время ответа (с) по моменту отправки (мин от старта)",
                null,
                listOf(
                    Series(
                        "ответ по существу",
                        BLUE,
                        records.filter { it.answered }.map {
                            minutes(it.sentAtMs, loadStartMs) to
                                it.latencyMs / MS
                        },
                        line = false,
                    ),
                    Series(
                        "отказ или сбой",
                        ORANGE,
                        records.filterNot { it.answered }.map {
                            minutes(it.sentAtMs, loadStartMs) to
                                it.latencyMs / MS
                        },
                        line = false,
                    ),
                ),
            ),
            chart(
                "Очередь бота: ждут места (мин от старта)",
                null,
                listOf(Series("ждут", BLUE, gauge(samples, "bot_queue_waiting", loadStartMs))),
            ),
            chart(
                "CPU контейнера бота, % одного ядра (мин от старта)",
                null,
                listOf(Series("CPU бота", BLUE, docker(samples, loadStartMs))),
            ),
        )
        Files.writeString(dir.resolve("charts.html"), page(title, charts))
    }

    /**
     * Сводные графики нескольких прогонов: p95 и пропускная способность от нагрузки, по линии на прогон.
     * Цвета прогонов — по порядку слотов эталонной палитры (не больше четырёх: дальше линии не различить).
     *
     * @param file куда записать HTML.
     * @param title заголовок страницы.
     * @param runs подпись прогона → его отрезки.
     * @param targetP95Ms цель p95 для пунктирной линии.
     */
    fun writeComparison(
        file: Path,
        title: String,
        runs: Map<String, List<PhaseRow>>,
        targetP95Ms: Long,
    ) {
        require(runs.size <= SERIES_COLORS.size) { "Не больше ${SERIES_COLORS.size} прогонов на графике" }
        val colored = runs.entries.zip(SERIES_COLORS)
        val loads = runs.values.flatten().map { it.load }
        val target = listOf(loads.min() to targetP95Ms / MS, loads.max() to targetP95Ms / MS)
        val charts = listOf(
            chart(
                "p95 времени ответа, с, от числа одновременных пользователей",
                null,
                colored.map { (run, color) -> Series(run.key, color, run.value.mapNotNull { r -> r.p95Ms?.let { r.load to it / MS } }) } +
                    Series("цель p95 (M-3)", MUTED, target, dashed = true),
                loads.distinct().sorted(),
            ),
            chart(
                "Пропускная способность, ответов в минуту, от числа одновременных пользователей",
                null,
                colored.map { (run, color) -> Series(run.key, color, run.value.map { it.load to it.throughputPerMinute }) },
                loads.distinct().sorted(),
            ),
        )
        Files.createDirectories(file.toAbsolutePath().parent)
        Files.writeString(file, page(title, charts))
    }

    /** Значения датчика бота во времени (сумма по меткам в каждом снятии). */
    private fun gauge(
        samples: List<MetricSample>,
        name: String,
        loadStartMs: Long,
    ) = samples
        .filter { it.source == "bot" && it.name == name }
        .groupBy { it.atMs }
        .map { (at, points) -> minutes(at, loadStartMs) to points.sumOf { it.value } }
        .sortedBy { it.first }

    /** CPU контейнера бота во времени. */
    private fun docker(
        samples: List<MetricSample>,
        loadStartMs: Long,
    ) = samples
        .filter { it.source == "docker" && it.name == "cpu_percent" && it.labels["container"].orEmpty().contains("-bot-") }
        .map { minutes(it.atMs, loadStartMs) to it.value }
        .sortedBy { it.first }

    private fun minutes(
        atMs: Long,
        loadStartMs: Long,
    ) = (atMs - loadStartMs) / MS_PER_MINUTE

    /**
     * Один график SVG.
     *
     * @param xLabels подписи категорий по оси X; `null` — ось X числовая.
     * @param xTickValues подписи числовой оси X в этих точках (ступени нагрузки); `null` — равные шаги.
     */
    private fun chart(
        title: String,
        xLabels: List<String>?,
        series: List<Series>,
        xTickValues: List<Double>? = null,
    ): String {
        val all = series.flatMap { it.points }
        if (all.isEmpty()) return "<section><h2>$title</h2><p>Нет данных.</p></section>"
        val xMin = if (xLabels != null) -0.5 else all.minOf { it.first }.coerceAtMost(0.0)
        val xMax = if (xLabels != null) xLabels.size - 0.5 else all.maxOf { it.first }.coerceAtLeast(xMin + 1)
        val yMax = niceCeiling(all.maxOf { it.second }.coerceAtLeast(1.0) * HEADROOM)
        val px = { v: Double -> LEFT + (v - xMin) / (xMax - xMin) * (WIDTH - LEFT - RIGHT) }
        val py = { v: Double -> HEIGHT - BOTTOM - v / yMax * (HEIGHT - TOP - BOTTOM) }
        val svg = buildString {
            append("""<svg viewBox="0 0 $WIDTH $HEIGHT" role="img" aria-label="${escape(title)}">""")
            (0..GRID_LINES).forEach { i ->
                val v = yMax / GRID_LINES * i
                append("""<line class="grid" x1="$LEFT" x2="${WIDTH - RIGHT}" y1="${f(py(v))}" y2="${f(py(v))}"/>""")
                append("""<text class="tick" x="${LEFT - 6}" y="${f(py(v) + 4)}" text-anchor="end">${f1(v)}</text>""")
            }
            (xTickValues?.map { it to f1(it).removeSuffix(",0") } ?: xTicks(xLabels, xMin, xMax)).forEach { (v, label) ->
                append("""<text class="tick" x="${f(px(v))}" y="${HEIGHT - BOTTOM + 16}" text-anchor="middle">${escape(label)}</text>""")
            }
            series.forEach { s ->
                if (s.line && s.points.size > 1) {
                    val path = s.points.joinToString(" ") { "${f(px(it.first))},${f(py(it.second))}" }
                    val dash = if (s.dashed) """ stroke-dasharray="6 4"""" else ""
                    append("""<polyline fill="none" stroke="${s.color}" stroke-width="2"$dash points="$path"/>""")
                }
                if (!s.dashed) {
                    val radius = if (s.line) MARKER_RADIUS else DOT_RADIUS
                    s.points.forEach { (xv, yv) ->
                        val tip = "${s.name}: ${f1(yv)} (${xLabels?.getOrNull(xv.toInt()) ?: f1(xv)})"
                        append(
                            """<circle cx="${f(
                                px(xv),
                            )}" cy="${f(py(yv))}" r="$radius" fill="${s.color}" class="mark"><title>${escape(tip)}</title></circle>""",
                        )
                    }
                }
            }
            append("</svg>")
        }
        val legend = if (series.size > 1) {
            series.joinToString("", "<div class=\"legend\">", "</div>") {
                """<span><i style="background:${it.color}"></i>${escape(it.name)}</span>"""
            }
        } else {
            ""
        }
        return "<section><h2>${escape(title)}</h2>$legend$svg</section>"
    }

    /** Верх оси Y, кратный круглому шагу (1, 2, 2,5 или 5 × 10ⁿ на деление): подписи сетки читаются без дробей. */
    private fun niceCeiling(value: Double): Double {
        val rawStep = value / GRID_LINES
        val magnitude = Math.pow(10.0, Math.floor(Math.log10(rawStep)))
        val step = NICE_STEPS.first { it * magnitude >= rawStep } * magnitude
        return step * GRID_LINES
    }

    /** Подписи оси X: категории или 6 равных шагов. */
    private fun xTicks(
        labels: List<String>?,
        min: Double,
        max: Double,
    ): List<Pair<Double, String>> = labels?.mapIndexed { i, label -> i.toDouble() to label }
        ?: (0..X_TICKS).map { i -> (min + (max - min) / X_TICKS * i).let { it to f1(it) } }

    /** Страница с графиками; светлая и тёмная тема. */
    private fun page(
        title: String,
        charts: List<String>,
    ) = """<!doctype html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${escape(title)}</title><style>
:root{--surface:#fcfcfb;--text:#0b0b0b;--muted:#52514e;--grid:#e4e3df}
@media (prefers-color-scheme:dark){:root{--surface:#1a1a19;--text:#f0efec;--muted:#c3c2b7;--grid:#383835}}
body{background:var(--surface);color:var(--text);font:14px/1.4 system-ui,sans-serif;margin:0 auto;max-width:960px;padding:16px}
h1{font-size:20px}h2{font-size:15px;font-weight:600;margin:24px 0 4px}svg{width:100%;height:auto;display:block}
.grid{stroke:var(--grid);stroke-width:1}.tick{fill:var(--muted);font-size:11px}.mark:hover{stroke:var(--text);stroke-width:2}
.legend{display:flex;gap:16px;color:var(--muted);font-size:12px}.legend i{display:inline-block;width:10px;height:10px;border-radius:2px;margin-right:6px}
</style></head><body><h1>${escape(title)}</h1>${charts.joinToString("")}</body></html>
"""

    private fun f(v: Double) = String.format(Locale.ROOT, "%.1f", v)

    private fun f1(v: Double) = String.format(Locale.ROOT, "%.1f", v).replace('.', ',')

    private fun escape(text: String) = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 300
        const val LEFT = 56
        const val RIGHT = 16
        const val TOP = 12
        const val BOTTOM = 32
        const val GRID_LINES = 4
        const val X_TICKS = 6
        const val HEADROOM = 1.1
        const val MARKER_RADIUS = 4
        const val DOT_RADIUS = 2.5
        const val MS = 1000.0
        const val MS_PER_MINUTE = 60_000.0
        const val PERCENT = 100.0
        const val BLUE = "#2a78d6"
        const val ORANGE = "#eb6834"
        const val MUTED = "#8a8984"

        /** Слоты 1–4 эталонной палитры dataviz: синий, оранжевый, бирюзовый, жёлтый. */
        val NICE_STEPS = listOf(1.0, 2.0, 2.5, 5.0, 10.0)
        val SERIES_COLORS = listOf(BLUE, ORANGE, "#1baf7a", "#eda100")
    }
}
