package shuman.bsu.famcs.llmstub.completion.service

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import shuman.bsu.famcs.llmstub.completion.dto.ChatCompletionRequest
import shuman.bsu.famcs.llmstub.completion.dto.ChatCompletionResponse
import shuman.bsu.famcs.llmstub.completion.dto.ChatMessageDto
import shuman.bsu.famcs.llmstub.completion.model.CompletionOutcome
import shuman.bsu.famcs.llmstub.completion.model.StubRole
import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties
import shuman.bsu.famcs.llmstub.limit.model.LimitDecision
import shuman.bsu.famcs.llmstub.limit.service.ProviderLimiter
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlin.random.Random

/**
 * Обработка одного вызова модели: роль → ответ и токены → лимит провайдера → задержка → ответ.
 * Задержка — обычный `Thread.sleep`: заглушка работает на виртуальных потоках, тысячи ждущих вызовов ей не мешают.
 * Поступление запроса считается в `stub.chat.received` до задержки, исход — отдельно в `stub.calls`.
 */
@Service
class CompletionService(
    private val roles: RoleDetector,
    private val composer: ReplyComposer,
    private val limiter: ProviderLimiter,
    private val properties: StubProperties,
    private val meters: MeterRegistry,
    private val clock: Clock,
    private val random: Random = Random.Default,
) {
    /**
     * @param request запрос бота.
     * @return ответ модели или отказ по лимиту.
     */
    fun complete(request: ChatCompletionRequest): CompletionOutcome {
        meters.counter("stub.chat.received", "model", request.model).increment()
        val role = roles.detect(request.messages)
        val text = composer.compose(role, request.messages)
        val promptTokens = composer.tokens(request.messages.joinToString("") { it.content.orEmpty() })
        val completionTokens = composer.tokens(text)

        when (limiter.tryAcquire(request.model, promptTokens + completionTokens)) {
            LimitDecision.RequestsExceeded -> return rejected(request.model, role, CompletionOutcome.RequestsExceeded)
            LimitDecision.TokensExceeded -> return rejected(request.model, role, CompletionOutcome.TokensExceeded)
            LimitDecision.Allowed -> Unit
        }
        Thread.sleep(latencyFor(role))
        count(request.model, role, "success")
        meters.counter("stub.tokens", "model", request.model, "direction", "input").increment(promptTokens.toDouble())
        meters.counter("stub.tokens", "model", request.model, "direction", "output").increment(completionTokens.toDouble())
        return CompletionOutcome.Answered(
            ChatCompletionResponse(
                id = "stub-${UUID.randomUUID()}",
                created = clock.instant().epochSecond,
                model = request.model,
                choices = listOf(ChatCompletionResponse.Choice(0, ChatMessageDto("assistant", text), "stop")),
                usage = ChatCompletionResponse.Usage(promptTokens, completionTokens, promptTokens + completionTokens),
            ),
        )
    }

    /** Случайная задержка из отрезка роли, равномерно. */
    private fun latencyFor(role: StubRole): Duration {
        val range = when (role) {
            StubRole.CLASSIFIER -> properties.latency.classifier
            StubRole.REWRITER -> properties.latency.rewriter
            StubRole.SUMMARIZER -> properties.latency.summarizer
            StubRole.GENERATOR -> properties.latency.generator
            StubRole.CHAT -> properties.latency.chat
        }
        val spread = range.max.toMillis() - range.min.toMillis()
        return range.min.plusMillis(if (spread == 0L) 0 else random.nextLong(spread + 1))
    }

    /** Отказ по лимиту считается сразу, без задержки: Alibaba тоже отвечает 429 немедленно. */
    private fun rejected(
        model: String,
        role: StubRole,
        outcome: CompletionOutcome,
    ): CompletionOutcome {
        count(model, role, if (outcome == CompletionOutcome.RequestsExceeded) "rpm_exceeded" else "tpm_exceeded")
        return outcome
    }

    /** Счётчик вызовов по модели, роли и исходу. */
    private fun count(
        model: String,
        role: StubRole,
        outcome: String,
    ) = meters.counter("stub.calls", "model", model, "role", role.name.lowercase(), "outcome", outcome).increment()
}
