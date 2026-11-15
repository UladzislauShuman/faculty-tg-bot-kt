package shuman.bsu.famcs.llmstub.limit.model

/** Решение ограничителя по одному запросу к модели. */
sealed interface LimitDecision {
    /** Запрос пропущен и учтён в окне. */
    data object Allowed : LimitDecision

    /** Превышен лимит запросов в минуту (у Alibaba — `Throttling.RateQuota`). */
    data object RequestsExceeded : LimitDecision

    /** Превышен лимит токенов в минуту (у Alibaba — `Throttling.AllocationQuota`). */
    data object TokensExceeded : LimitDecision
}
