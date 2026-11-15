package shuman.bsu.famcs.llmstub.completion.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty

/**
 * Тело `POST /v1/chat/completions`. Остальные поля OpenAI (температура, `enable_thinking` и другие) заглушке не нужны и пропускаются.
 *
 * @property model имя модели: по нему считаются лимиты.
 * @property messages сообщения промпта.
 */
data class ChatCompletionRequest(
    @field:NotBlank val model: String,
    @field:NotEmpty val messages: List<ChatMessageDto>,
)
