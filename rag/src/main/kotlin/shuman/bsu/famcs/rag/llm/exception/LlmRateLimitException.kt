package shuman.bsu.famcs.rag.llm.exception

/**
 * Провайдер ограничил частоту запросов (HTTP 429): у Alibaba — запросы или токены в минуту на модель и аккаунт.
 * Модель исправна, лимит снимается обычно в течение минуты, поэтому клиент ждёт и повторяет вызов той же модели
 * (`bot.llm.resilience.rate-limit`). В размыкатель не считается: всплеск нагрузки — не поломка провайдера.
 */
class LlmRateLimitException(message: String, cause: Throwable? = null) : LlmException(message, cause) {
    override val retryable = false
    override val countsAsProviderFailure = false
}
