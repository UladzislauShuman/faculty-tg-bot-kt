package shuman.bsu.famcs.rag.knowledge.rerank.exception

/**
 * Внешний реранкер не ответил (сеть, таймаут, лимит, ошибка сервера) и после повтора.
 *
 * Запасного локального реранкера нет (решение автора 2026-11-13): вопрос заканчивается сообщением «сервис недоступен,
 * ответ ищите на сайте», а не выдачей без переранжирования.
 */
class RerankerUnavailableException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
