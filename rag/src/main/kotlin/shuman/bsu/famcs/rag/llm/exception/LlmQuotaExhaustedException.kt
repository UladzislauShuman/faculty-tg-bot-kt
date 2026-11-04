package shuman.bsu.famcs.rag.llm.exception

/**
 * Исчерпаны квота или деньги. Откладывается на долгую паузу только модель, у которой это случилось: у Alibaba Model Studio
 * бесплатный пакет свой у каждой модели, и соседние модели того же провайдера продолжают работать.
 * Поэтому ошибка не считается сбоем провайдера для ограничителя: иначе одна выбранная модель отключала бы весь провайдер.
 */
class LlmQuotaExhaustedException(message: String, cause: Throwable? = null) : LlmException(message, cause) {
    override val retryable = false
    override val countsAsProviderFailure = false
}
