package shuman.bsu.famcs.rag.llm.model

/**
 * Один успешный вызов модели в рамках вопроса: что ушло в модель и что вернулось. Нужен проверкам качества — увидеть итоговый
 * промпт каждой роли. В журнал не пишется: в промпте вопрос пользователя и история диалога.
 *
 * @property role роль вызова.
 * @property provider провайдер.
 * @property model модель, которая ответила.
 * @property messages сообщения запроса по порядку.
 * @property reply текст ответа модели.
 * @property usage токены вызова.
 */
data class LlmCallRecord(
    val role: LlmRole,
    val provider: String,
    val model: String,
    val messages: List<LlmMessage>,
    val reply: String,
    val usage: TokenUsage,
)
