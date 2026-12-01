package shuman.bsu.famcs.llmstub.completion.dto

/**
 * Сообщение чата в формате OpenAI.
 *
 * @property role автор: `system`, `user`, `assistant`.
 * @property content текст; у служебных сообщений может отсутствовать.
 */
data class ChatMessageDto(
    val role: String,
    val content: String? = null,
)
