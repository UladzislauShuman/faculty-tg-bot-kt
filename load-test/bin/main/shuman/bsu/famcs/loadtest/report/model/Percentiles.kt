package shuman.bsu.famcs.loadtest.report.model

/**
 * Перцентили выборки по методу ближайшего ранга, мс. Все `null`, если выборка пуста.
 *
 * @property count размер выборки.
 */
data class Percentiles(
    val count: Int,
    val p50: Long?,
    val p95: Long?,
    val p99: Long?,
    val max: Long?,
) {
    companion object {
        /** Перцентили значений; порядок значений не важен. */
        fun of(values: List<Long>): Percentiles {
            if (values.isEmpty()) return Percentiles(0, null, null, null, null)
            val sorted = values.sorted()
            return Percentiles(sorted.size, rank(sorted, P50), rank(sorted, P95), rank(sorted, P99), sorted.last())
        }

        /** Ближайший ранг: наименьшее значение, не меньше которого доля [quantile] выборки. */
        private fun rank(
            sorted: List<Long>,
            quantile: Double,
        ): Long = sorted[(Math.ceil(quantile * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]

        private const val P50 = 0.50
        private const val P95 = 0.95
        private const val P99 = 0.99
    }
}
