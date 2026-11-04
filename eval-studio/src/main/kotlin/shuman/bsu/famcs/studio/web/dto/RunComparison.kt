package shuman.bsu.famcs.studio.web.dto

/**
 * Сравнение двух прогонов по общим вопросам.
 *
 * @property a первый прогон.
 * @property b второй.
 * @property metrics метрики обоих.
 * @property common сколько общих вопросов.
 * @property lost номера вопросов: в первом верно, во втором нет.
 * @property gained номера вопросов: в первом неверно, во втором верно.
 * @property chiSquare χ² McNemar по потерянным и полученным (с поправкой); больше 3,84 — различие значимо при 5%.
 * @property sameJudge одинаковый ли судья: при разных судьях сравнение «верно» ненадёжно.
 */
data class RunComparison(
    val a: String,
    val b: String,
    val metrics: List<MetricComparison>,
    val common: Int,
    val lost: List<Int>,
    val gained: List<Int>,
    val chiSquare: Double,
    val sameJudge: Boolean,
)
