package shuman.bsu.famcs.rag.api.model

/**
 * Вызов модели в трассе ответа: роль, модель, итоговый промпт по сообщениям и ответ. Отдаётся только проверкам (`trace=true`).
 *
 * @property role роль вызова (`CLASSIFIER`, `REWRITER`, `GENERATOR` и другие).
 * @property model модель, которая ответила.
 * @property messages сообщения запроса: автор (`SYSTEM`, `USER`, `ASSISTANT`) и текст.
 * @property reply ответ модели.
 * @property tokensIn токены на вход.
 * @property tokensOut токены на выход.
 */
data class TraceLlmCall(
    val role: String,
    val model: String,
    val messages: List<Pair<String, String>>,
    val reply: String,
    val tokensIn: Int,
    val tokensOut: Int,
)
