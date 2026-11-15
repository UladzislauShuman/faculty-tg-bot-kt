package shuman.bsu.famcs.llmstub.limit.service.implementation

import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties
import shuman.bsu.famcs.llmstub.limit.model.LimitDecision
import shuman.bsu.famcs.llmstub.limit.service.ProviderLimiter
import java.time.Clock
import java.time.Instant
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/**
 * Скользящее окно на каждую модель: последние запросы с их токенами за `window`.
 * Окно, а не корзина с пополнением: так лимит «в минуту» читается буквально и совпадает с описанием Alibaba.
 */
class SlidingWindowProviderLimiterImpl(
    private val limits: StubProperties.Limits,
    private val clock: Clock,
) : ProviderLimiter {
    /** Запрос в окне: когда пришёл и сколько токенов занял. */
    private class Entry(
        val at: Instant,
        val tokens: Int,
    )

    /** Окно одной модели. Доступ под блокировкой самого окна: модели не мешают друг другу. */
    private class Window {
        val entries = ArrayDeque<Entry>()
        var tokens = 0L
    }

    private val windows = ConcurrentHashMap<String, Window>()

    override fun tryAcquire(
        model: String,
        tokens: Int,
    ): LimitDecision {
        if (!limits.enabled) return LimitDecision.Allowed
        val window = windows.computeIfAbsent(model) { Window() }
        val now = clock.instant()
        synchronized(window) {
            evictExpired(window, now)
            if (limits.requestsPerMinute > 0 && window.entries.size >= limits.requestsPerMinute) return LimitDecision.RequestsExceeded
            if (limits.tokensPerMinute > 0 && window.tokens + tokens > limits.tokensPerMinute) return LimitDecision.TokensExceeded
            window.entries.addLast(Entry(now, tokens))
            window.tokens += tokens
            return LimitDecision.Allowed
        }
    }

    /** Убирает из окна запросы старше `window`. */
    private fun evictExpired(
        window: Window,
        now: Instant,
    ) {
        val border = now.minus(limits.window)
        while (window.entries.isNotEmpty() && !window.entries
                .first()
                .at
                .isAfter(border)
        ) {
            window.tokens -= window.entries.removeFirst().tokens
        }
    }
}
