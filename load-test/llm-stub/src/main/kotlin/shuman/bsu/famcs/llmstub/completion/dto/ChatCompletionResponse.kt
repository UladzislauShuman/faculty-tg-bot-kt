package shuman.bsu.famcs.llmstub.completion.dto

/**
 * Ответ `POST /v1/chat/completions` в формате OpenAI. Имена полей в JSON — snake_case (`spring.jackson.property-naming-strategy`).
 *
 * @property id номер ответа.
 * @property created время ответа, секунды Unix.
 * @property model модель из запроса.
 * @property choices один вариант ответа.
 * @property usage расход токенов: бот считает по нему стоимость и бюджет.
 */
data class ChatCompletionResponse(
    val id: String,
    val created: Long,
    val model: String,
    val choices: List<Choice>,
    val usage: Usage,
) {
    /** Тип объекта по спецификации OpenAI. */
    val `object`: String = "chat.completion"

    /** Вариант ответа. */
    data class Choice(
        val index: Int,
        val message: ChatMessageDto,
        val finishReason: String,
    )

    /** Расход токенов. */
    data class Usage(
        val promptTokens: Int,
        val completionTokens: Int,
        val totalTokens: Int,
    )
}
