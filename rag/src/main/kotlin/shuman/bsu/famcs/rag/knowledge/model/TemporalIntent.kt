package shuman.bsu.famcs.rag.knowledge.model

/**
 * Временное намерение вопроса: режим и годы, о которых спрашивают.
 *
 * @property mode режим.
 * @property years годы вопроса; не пусто только в режиме [TemporalMode.AS_OF].
 */
data class TemporalIntent(
    val mode: TemporalMode,
    val years: Set<Int> = emptySet(),
) {
    companion object {
        /** Нынешнее положение без годов: режим по умолчанию. */
        val CURRENT = TemporalIntent(TemporalMode.CURRENT)

        /** Вопрос об истории без годов. */
        val HISTORICAL = TemporalIntent(TemporalMode.HISTORICAL)
    }
}
