package shuman.bsu.famcs.llmstub.completion.controller

import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import shuman.bsu.famcs.llmstub.completion.dto.ChatCompletionRequest
import shuman.bsu.famcs.llmstub.completion.dto.ProviderErrorResponse
import shuman.bsu.famcs.llmstub.completion.model.CompletionOutcome
import shuman.bsu.famcs.llmstub.completion.service.CompletionService

/**
 * OpenAI-совместимый вход заглушки. Бот обращается к нему как к Qwen: `QWEN_BASE_URL=http://llm-stub:8089/v1`.
 * Ключ API не проверяется: заглушка слушает только сеть стека нагрузочного теста.
 */
@RestController
class ChatCompletionController(
    private val completions: CompletionService,
) {
    /**
     * @param request модель и сообщения промпта.
     * @return 200 с ответом модели или 429 с телом ошибки Alibaba.
     */
    @PostMapping("/v1/chat/completions")
    fun complete(
        @Valid @RequestBody request: ChatCompletionRequest,
    ): ResponseEntity<Any> = when (val outcome = completions.complete(request)) {
        is CompletionOutcome.Answered -> {
            ResponseEntity.ok(outcome.response)
        }

        CompletionOutcome.RequestsExceeded -> {
            tooManyRequests("Requests rate limit exceeded, please try again later.", "limit_requests")
        }

        CompletionOutcome.TokensExceeded -> {
            tooManyRequests("You exceeded your current quota, please check your plan and billing details.", "insufficient_quota")
        }
    }

    /** Ответ 429 в формате ошибки OpenAI-совместимого режима Alibaba. */
    private fun tooManyRequests(
        message: String,
        code: String,
    ): ResponseEntity<Any> = ResponseEntity
        .status(
            HttpStatus.TOO_MANY_REQUESTS,
        ).body(ProviderErrorResponse(ProviderErrorResponse.Error(message, code, code)))
}
