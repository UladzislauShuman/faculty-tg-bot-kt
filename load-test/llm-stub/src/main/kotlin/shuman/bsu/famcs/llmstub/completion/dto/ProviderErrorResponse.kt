package shuman.bsu.famcs.llmstub.completion.dto

/**
 * Тело ошибки 429 в том виде, в каком его отдаёт OpenAI-совместимый режим Alibaba (пересказ документации, ADR-014).
 * Бот различает по `code` лимит запросов (`limit_requests`) и лимит токенов (`insufficient_quota` в ответе 429).
 *
 * @property error код, тип и текст ошибки.
 */
data class ProviderErrorResponse(
    val error: Error,
) {
    /** Описание ошибки. */
    data class Error(
        val message: String,
        val type: String,
        val code: String,
    )
}
