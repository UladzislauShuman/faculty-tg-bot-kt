package shuman.bsu.famcs.llmstub.limit

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties
import shuman.bsu.famcs.llmstub.limit.model.LimitDecision
import shuman.bsu.famcs.llmstub.limit.service.implementation.SlidingWindowProviderLimiterImpl
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals

/** Лимиты провайдера в заглушке: окно на модель, отказ без учёта, освобождение окна со временем. */
class SlidingWindowProviderLimiterImplTest {
    /** Часы, которые тест двигает сам. */
    private class ManualClock(
        var now: Instant = Instant.parse("2026-11-11T10:00:00Z"),
    ) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?) = this

        override fun instant() = now
    }

    private fun limiter(
        rpm: Int = 2,
        tpm: Long = 0,
        clock: Clock = ManualClock(),
        enabled: Boolean = true,
    ) = SlidingWindowProviderLimiterImpl(StubProperties.Limits(enabled, rpm, tpm, Duration.ofSeconds(60)), clock)

    @Test
    fun `сверх лимита запросов в минуту модель отвечает отказом`() {
        val limiter = limiter(rpm = 2)

        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 10))
        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 10))
        assertEquals(LimitDecision.RequestsExceeded, limiter.tryAcquire("flash", 10))
    }

    @Test
    fun `у каждой модели своё окно`() {
        val limiter = limiter(rpm = 1)

        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 10))
        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("plus", 10))
        assertEquals(LimitDecision.RequestsExceeded, limiter.tryAcquire("flash", 10))
    }

    @Test
    fun `лимит токенов считает вход и выход вместе, отклонённый запрос окно не занимает`() {
        val limiter = limiter(rpm = 0, tpm = 100)

        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 60))
        assertEquals(LimitDecision.TokensExceeded, limiter.tryAcquire("flash", 50))
        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 40))
    }

    @Test
    fun `через минуту окно освобождается`() {
        val clock = ManualClock()
        val limiter = limiter(rpm = 1, clock = clock)
        limiter.tryAcquire("flash", 10)

        clock.now = clock.now.plusSeconds(59)
        assertEquals(LimitDecision.RequestsExceeded, limiter.tryAcquire("flash", 10))
        clock.now = clock.now.plusSeconds(1)
        assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 10))
    }

    @Test
    fun `выключенные лимиты пропускают всё`() {
        val limiter = limiter(rpm = 1, enabled = false)

        repeat(5) { assertEquals(LimitDecision.Allowed, limiter.tryAcquire("flash", 10)) }
    }
}
