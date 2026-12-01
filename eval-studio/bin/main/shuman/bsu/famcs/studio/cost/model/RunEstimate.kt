package shuman.bsu.famcs.studio.cost.model

/**
 * Оценка прогона до запуска.
 *
 * @property usd стоимость в долларах; `null`, если цена какой-то модели неизвестна.
 * @property tokensIn ожидаемые токены на вход (бот и судья).
 * @property tokensOut ожидаемые токены на выход.
 * @property seconds ожидаемая длительность всех этапов.
 * @property stageSeconds ожидаемая длительность по этапам.
 * @property notes откуда числа и какие допущения.
 */
data class RunEstimate(
    val usd: Double?,
    val tokensIn: Long,
    val tokensOut: Long,
    val seconds: Long,
    val stageSeconds: Map<String, Long>,
    val notes: List<String>,
)
