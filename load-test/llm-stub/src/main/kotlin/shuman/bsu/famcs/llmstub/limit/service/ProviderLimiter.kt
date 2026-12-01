package shuman.bsu.famcs.llmstub.limit.service

import shuman.bsu.famcs.llmstub.limit.model.LimitDecision

/** Лимиты провайдера на модель: сколько запросов и токенов модель принимает за окно. */
interface ProviderLimiter {
    /**
     * Пропускает запрос или отказывает. Пропущенный запрос сразу учитывается в окне, отклонённый — нет (как у Alibaba).
     *
     * @param model имя модели: лимиты у каждой модели свои.
     * @param tokens токены запроса и ответа вместе.
     */
    fun tryAcquire(
        model: String,
        tokens: Int,
    ): LimitDecision
}
