package shuman.bsu.famcs.loadtest.metrics.service

import shuman.bsu.famcs.loadtest.metrics.model.MetricSample

/**
 * Разбирает текстовый формат Prometheus (`/actuator/prometheus`): строки `имя{метки} значение`.
 * Своего разбора достаточно: формат простой, а клиентская библиотека Prometheus ради одной функции не нужна.
 */
class PrometheusTextParser {
    /**
     * @param text ответ `/actuator/prometheus`.
     * @param source метка источника в данных прогона.
     * @param atMs время снятия.
     * @param prefixes какие метрики оставить (начало имени).
     */
    fun parse(
        text: String,
        source: String,
        atMs: Long,
        prefixes: List<String>,
    ): List<MetricSample> = text
        .lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { parseLine(it, source, atMs) }
        .filter { sample -> prefixes.any { sample.name.startsWith(it) } }
        .toList()

    /** Одна строка; строка в чужом формате пропускается. */
    private fun parseLine(
        line: String,
        source: String,
        atMs: Long,
    ): MetricSample? {
        val match = LINE.matchEntire(line.trim()) ?: return null
        val (name, labelText, valueText) = match.destructured
        val value = valueText.toDoubleOrNull() ?: return null
        val labels = LABEL.findAll(labelText).associate { it.groupValues[1] to it.groupValues[2].replace("\\\"", "\"") }
        return MetricSample(atMs, source, name, labels, value)
    }

    private companion object {
        /** `имя{метки} значение [время]`; метки необязательны. */
        val LINE = Regex("""([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{(.*)})?\s+(\S+)(?:\s+\d+)?""")
        val LABEL = Regex("""([a-zA-Z_][a-zA-Z0-9_]*)="((?:[^"\\]|\\.)*)"""")
    }
}
