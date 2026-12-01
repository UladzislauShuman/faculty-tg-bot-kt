package shuman.bsu.famcs.studio.web.dto

/**
 * Метрика в сравнении двух прогонов.
 *
 * @property id идентификатор метрики.
 * @property a значение в первом прогоне.
 * @property b значение во втором.
 */
data class MetricComparison(
    val id: String,
    val a: Double?,
    val b: Double?,
)
