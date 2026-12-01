package shuman.bsu.famcs.loadtest.report.model

/**
 * Строка `phases.csv` прошлого прогона: то, что нужно для сравнения прогонов на одном графике.
 *
 * @property load нагрузка отрезка (пользователей или вопросов в секунду).
 * @property throughputPerMinute ответов по существу в минуту.
 * @property p50Ms медиана времени ответа, мс; `null` — ответов не было.
 * @property p95Ms 95-й перцентиль времени ответа, мс.
 * @property overloadedShare доля отказов «перегрузка», 0–1.
 */
data class PhaseRow(
    val load: Double,
    val throughputPerMinute: Double,
    val p50Ms: Long?,
    val p95Ms: Long?,
    val overloadedShare: Double,
)
