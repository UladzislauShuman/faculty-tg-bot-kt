package shuman.bsu.famcs.rag.llm.service.implementation

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import shuman.bsu.famcs.rag.llm.configuration.properties.LlmProperties
import shuman.bsu.famcs.rag.llm.exception.LlmAuthenticationException
import shuman.bsu.famcs.rag.llm.exception.LlmException
import shuman.bsu.famcs.rag.llm.exception.LlmProviderUnavailableException
import shuman.bsu.famcs.rag.llm.exception.LlmQuotaExhaustedException
import shuman.bsu.famcs.rag.llm.exception.LlmRateLimitException
import shuman.bsu.famcs.rag.llm.exception.LlmUnavailableException
import shuman.bsu.famcs.rag.llm.model.LlmCallRecord
import shuman.bsu.famcs.rag.llm.model.LlmReply
import shuman.bsu.famcs.rag.llm.model.LlmRequest
import shuman.bsu.famcs.rag.llm.model.LlmRole
import shuman.bsu.famcs.rag.llm.model.ProviderCall
import shuman.bsu.famcs.rag.llm.model.TokenUsage
import shuman.bsu.famcs.rag.llm.provider.ManagedProvider
import shuman.bsu.famcs.rag.llm.service.LlmClient
import shuman.bsu.famcs.rag.llm.service.LlmUsageCollector
import shuman.bsu.famcs.rag.llm.service.LlmUsageListener
import shuman.bsu.famcs.rag.platform.notification.Alerts
import shuman.bsu.famcs.rag.platform.text.TokenEstimator
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlin.time.toKotlinDuration

private val log = KotlinLogging.logger {}

/**
 * Клиент LLM для ядра: выбирает цепочку по роли и проходит её до первого успеха.
 *
 * Порядок: основной провайдер → один повтор при временном сбое (5xx, таймаут, плохой ответ) → резервный → отказ.
 * При лимите частоты (429) вопрос сразу переливается на следующую модель цепочки (лимиты у Alibaba на модель). Если идти
 * некуда (резерв выключен или остальные модели отложены), клиент ждёт с растущей паузой и повторяет ту же модель, пока
 * суммарное ожидание меньше [rateLimit] `maxWait` (по умолчанию 3 мин); потом модель считается недоступной для этого вызова.
 * Модель с кончившейся квотой откладывается на [quotaPause] и до конца паузы пропускается без попыток.
 * При [fallbackEnabled] = `false` вызывается только первый шаг цепочки: так проверки качества идут на одной известной модели,
 * а не на смеси моделей, которые подменили друг друга по ходу прогона.
 * Каждый вызов считается в метриках, расход токенов уходит слушателям (дневные счётчики и бюджет).
 */
class ResilientLlmClient(
    private val roles: Map<LlmRole, RoleRuntime>,
    private val retry: LlmProperties.RetryProperties,
    private val quotaPause: Duration,
    private val fallbackEnabled: Boolean,
    private val rateLimit: LlmProperties.RateLimitProperties,
    private val tokenEstimator: TokenEstimator,
    private val usageListeners: List<LlmUsageListener>,
    private val meters: MeterRegistry,
    private val alerts: Alerts,
    private val random: Random = Random.Default,
) : LlmClient {
    /** Готовая к работе роль: параметры генерации и провайдеры цепочки уже под защитой. */
    class RoleRuntime(
        val settings: LlmProperties.RoleProperties,
        val chain: List<ChainStep>,
    )

    class ChainStep(
        val provider: ManagedProvider,
        val model: String,
    )

    override suspend fun complete(request: LlmRequest): LlmReply {
        val runtime = roles[request.role] ?: error("Роль ${request.role} не настроена в bot.llm.roles")
        val failures = mutableListOf<LlmException>()

        val chain = if (fallbackEnabled) runtime.chain else runtime.chain.take(1)
        for ((index, step) in chain.withIndex()) {
            if (step.provider.isPaused(step.model)) {
                log.debug { "Модель '${step.model}' провайдера '${step.provider.name}' отложена (квота), роль ${request.role}: пропускаем" }
                continue
            }
            val attempts = 1 + if (index == 0) retry.retriesOnPrimary else retry.retriesOnFallback
            var attempt = 1
            var throttledWait = kotlin.time.Duration.ZERO
            var throttledPause = rateLimit.firstBackoff.toKotlinDuration()
            while (attempt <= attempts) {
                val started = TimeSource.Monotonic.markNow()
                try {
                    val providerReply = step.provider.call(callFor(runtime, step, request), runtime.settings.callTimeout)
                    val elapsed = started.elapsedNow()
                    val usage = providerReply.usage ?: estimateUsage(request, providerReply.text)
                    recordSuccess(request.role, step.provider.name, elapsed, usage)
                    // Расход попадает в сборщик текущего сообщения (если он есть в контексте) и в общие счётчики.
                    currentCoroutineContext()[LlmUsageCollector]?.let { collector ->
                        collector.add(usage)
                        collector.record(
                            LlmCallRecord(
                                request.role,
                                step.provider.name,
                                providerReply.model,
                                request.messages,
                                providerReply.text,
                                usage,
                            ),
                        )
                    }
                    notifyUsage(request.role, step.provider.name, providerReply.model, usage)
                    if (index > 0) {
                        log.info { "Роль ${request.role}: ответил резерв '${step.provider.name}', модель '${step.model}'" }
                    }
                    return LlmReply(
                        text = providerReply.text,
                        usage = usage,
                        provider = step.provider.name,
                        model = providerReply.model,
                        elapsed = elapsed,
                    )
                } catch (e: LlmException) {
                    failures += e
                    recordFailure(request.role, step.provider.name, e)
                    log.warn {
                        "Роль ${request.role}, провайдер '${step.provider.name}', модель '${step.model}', попытка $attempt из $attempts: ${e.message}"
                    }
                    alertAdmins(step.provider.name, step.model, e)
                    if (e is LlmQuotaExhaustedException) step.provider.pauseFor(step.model, quotaPause)
                    // Лимит частоты. Если дальше в цепочке есть свободная модель — переливаем вопрос туда сразу: лимиты считаются
                    // на модель, вторая модель удваивает ёмкость. Иначе ждём эту же модель, попытка не тратится, предел — суммарное ожидание.
                    if (e is LlmRateLimitException && chain.drop(index + 1).any { !it.provider.isPaused(it.model) }) {
                        log.info { "Роль ${request.role}: лимит частоты у модели '${step.model}', переливаем на следующую модель цепочки" }
                        break
                    }
                    if (e is LlmRateLimitException) {
                        val pause = withJitter(throttledPause)
                        if (throttledWait + pause > rateLimit.maxWait.toKotlinDuration()) break
                        log.info { "Роль ${request.role}, модель '${step.model}': лимит частоты, ждём $pause (всего ждали $throttledWait)" }
                        delay(pause)
                        throttledWait += pause
                        throttledPause = minOf(throttledPause * 2, rateLimit.maxBackoff.toKotlinDuration())
                        continue
                    }
                    if (!e.retryable || attempt == attempts) break
                    delay(backoffWithJitter())
                    attempt++
                }
            }
        }
        throw LlmUnavailableException(
            "Все провайдеры роли ${request.role} отказали (${failures.size} ошибок)",
            failures.lastOrNull(),
        )
    }

    /** Сбои, которые требуют человека: кончилась квота, не принят ключ, провайдер отключён размыкателем. Повтор оповещения — не чаще раза в час. */
    private suspend fun alertAdmins(
        provider: String,
        model: String,
        error: LlmException,
    ) {
        when (error) {
            is LlmQuotaExhaustedException -> alerts.raise(
                "quota:$provider:$model",
                "У модели '$model' провайдера '$provider' исчерпана квота или деньги. Модель отложена на $quotaPause, " +
                    "цепочка идёт к следующей. Пополните счёт или поменяйте модели в цепочке.",
            )

            is LlmAuthenticationException -> alerts.raise(
                "auth:$provider",
                "Провайдер '$provider' не принял ключ или права. Проверьте ключ API и идентификатор каталога.",
            )

            is LlmProviderUnavailableException -> alerts.raise(
                "breaker:$provider",
                "Провайдер '$provider' отключён размыкателем после серии сбоев. Бот переключился на резерв (если он есть).",
            )

            else -> Unit
        }
    }

    /**
     * Собирает запрос к провайдеру: модель из шага цепочки, параметры генерации из настроек роли.
     *
     * @param runtime настройки роли.
     * @param step шаг цепочки (провайдер и модель).
     * @param request запрос от вызывающего.
     */
    private fun callFor(
        runtime: RoleRuntime,
        step: ChainStep,
        request: LlmRequest,
    ) = ProviderCall(
        model = step.model,
        messages = request.messages,
        temperature = runtime.settings.temperature,
        topP = runtime.settings.topP,
        maxOutputTokens = runtime.settings.maxOutputTokens,
    )

    /** Пауза перед повтором с разбросом, чтобы одновременные повторы не били по провайдеру разом. */
    private fun backoffWithJitter(): kotlin.time.Duration = withJitter(retry.backoff.toKotlinDuration())

    /**
     * Добавляет к паузе случайный разброс из настроек повторов.
     *
     * @param pause пауза без разброса.
     */
    private fun withJitter(pause: kotlin.time.Duration): kotlin.time.Duration {
        val spread = (random.nextDouble() * 2 - 1) * retry.jitter
        return pause * (1.0 + spread)
    }

    /** Провайдер не сообщил токены: оцениваем по длине. Лучше приблизительный учёт, чем никакого. */
    private fun estimateUsage(
        request: LlmRequest,
        replyText: String,
    ) = TokenUsage(
        inputTokens = tokenEstimator.estimate(request.messages.map { it.content }),
        outputTokens = tokenEstimator.estimate(replyText),
    )

    /**
     * Пишет метрики успешного вызова: число вызовов, время ответа, токены.
     *
     * @param role роль.
     * @param provider имя провайдера.
     * @param elapsed время вызова.
     * @param usage токены вызова.
     */
    private fun recordSuccess(
        role: LlmRole,
        provider: String,
        elapsed: kotlin.time.Duration,
        usage: TokenUsage,
    ) {
        val tag = role.metricTag()
        meters.counter("llm.calls", "provider", provider, "role", tag, "outcome", "success").increment()
        meters.timer("llm.latency", "provider", provider, "role", tag).record(elapsed.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        meters.counter("llm.tokens", "provider", provider, "role", tag, "direction", "input").increment(usage.inputTokens.toDouble())
        meters.counter("llm.tokens", "provider", provider, "role", tag, "direction", "output").increment(usage.outputTokens.toDouble())
    }

    /**
     * Пишет метрику неудачного вызова с типом ошибки.
     *
     * @param role роль.
     * @param provider имя провайдера.
     * @param error ошибка слоя LLM.
     */
    private fun recordFailure(
        role: LlmRole,
        provider: String,
        error: LlmException,
    ) {
        val outcome = error.javaClass.simpleName
            .removePrefix("Llm")
            .removeSuffix("Exception")
            .lowercase()
        meters.counter("llm.calls", "provider", provider, "role", role.metricTag(), "outcome", outcome).increment()
    }

    /**
     * Сообщает слушателям (бюджет токенов) о расходе. Сбой слушателя не должен ломать ответ пользователю.
     *
     * @param role роль.
     * @param provider имя провайдера.
     * @param model имя модели.
     * @param usage потраченные токены.
     */
    private suspend fun notifyUsage(
        role: LlmRole,
        provider: String,
        model: String,
        usage: TokenUsage,
    ) {
        for (listener in usageListeners) {
            try {
                listener.onUsage(role, provider, model, usage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Учёт расхода не должен ломать ответ пользователю.
                log.error(e) { "Не удалось учесть расход токенов (роль $role)" }
            }
        }
    }

    /** Метка роли для метрик: имя строчными буквами. */
    private fun LlmRole.metricTag() = name.lowercase()
}
