package shuman.bsu.famcs.llmstub.configuration

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties
import shuman.bsu.famcs.llmstub.limit.service.ProviderLimiter
import shuman.bsu.famcs.llmstub.limit.service.implementation.SlidingWindowProviderLimiterImpl
import java.time.Clock

/** Сборка заглушки: часы и ограничитель лимитов провайдера. */
@Configuration
@EnableConfigurationProperties(StubProperties::class)
class StubConfiguration {
    /** Системные часы: окно лимитов считается по ним. */
    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** Ограничитель «как у Alibaba»: скользящее окно запросов и токенов на каждую модель. */
    @Bean
    fun providerLimiter(
        properties: StubProperties,
        clock: Clock,
    ): ProviderLimiter = SlidingWindowProviderLimiterImpl(properties.limits, clock)
}
