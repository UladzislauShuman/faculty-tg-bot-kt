package shuman.bsu.famcs.llmstub.completion.model

import shuman.bsu.famcs.llmstub.completion.dto.ChatCompletionResponse

/** Итог вызова заглушки: ответ модели или отказ по лимиту провайдера. */
sealed interface CompletionOutcome {
    /** Модель ответила. */
    data class Answered(
        val response: ChatCompletionResponse,
    ) : CompletionOutcome

    /** Превышен лимит запросов в минуту. */
    data object RequestsExceeded : CompletionOutcome

    /** Превышен лимит токенов в минуту. */
    data object TokensExceeded : CompletionOutcome
}
