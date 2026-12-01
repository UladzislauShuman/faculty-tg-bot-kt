package shuman.bsu.famcs.studio.run.model

/**
 * Токены и стоимость прогона.
 *
 * @property estimatedUsd оценка до запуска; `null`, если цена модели неизвестна.
 * @property estimateNote как получена оценка (по какому прогону, какие допущения).
 * @property tokensIn токены бота на вход за весь прогон (по трассам ответов; судья не входит).
 * @property tokensOut токены бота на выход.
 * @property actualUsd стоимость токенов бота по ценам из настроек студии; `null`, если неизвестна.
 */
data class RunCost(
    val estimatedUsd: Double? = null,
    val estimateNote: String? = null,
    val tokensIn: Long = 0,
    val tokensOut: Long = 0,
    val actualUsd: Double? = null,
)
