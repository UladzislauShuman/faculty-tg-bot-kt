package shuman.bsu.famcs.rag.assistant.configuration

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import shuman.bsu.famcs.rag.api.FeedbackService
import shuman.bsu.famcs.rag.assistant.feedback.repository.AnswerLogRepository
import shuman.bsu.famcs.rag.assistant.feedback.repository.FeedbackRepository
import shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc.AnswerLogRepositoryJdbcImpl
import shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc.BatchedAnswerLogRepository
import shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc.FeedbackRepositoryJdbcImpl
import shuman.bsu.famcs.rag.assistant.feedback.service.implementation.FeedbackServiceImpl
import shuman.bsu.famcs.rag.platform.configuration.properties.StorageBatchProperties
import shuman.bsu.famcs.rag.platform.database.Database
import shuman.bsu.famcs.rag.platform.privacy.UserHasher
import shuman.bsu.famcs.rag.platform.runtime.ApplicationScope
import shuman.bsu.famcs.rag.platform.runtime.RequestBatcher
import java.time.Clock

/** Сборка модуля обратной связи: журнал ответов и оценки пользователей. */
@Configuration(proxyBeanMethods = false)
class FeedbackConfiguration {
    /** Журнал ответов: по записи журнала пользователь оценивает ответ. */
    @Bean
    fun answerLogRepository(
        database: Database,
        batching: StorageBatchProperties,
        scope: ApplicationScope,
        meters: MeterRegistry,
    ): AnswerLogRepository {
        val repository = AnswerLogRepositoryJdbcImpl(database)
        if (!batching.enabled) return repository
        val sizes = meters.summary("bot.storage.batch.size", "backend", "postgres")
        return BatchedAnswerLogRepository(RequestBatcher(scope, batching, sizes, repository::appendBatch))
    }

    /** Хранилище оценок в PostgreSQL. */
    @Bean
    fun feedbackRepository(
        database: Database,
        hasher: UserHasher,
    ): FeedbackRepository = FeedbackRepositoryJdbcImpl(database, hasher)

    /** Сервис оценок, который вызывают адаптеры. */
    @Bean
    fun feedbackService(
        repository: FeedbackRepository,
        clock: Clock,
    ): FeedbackService = FeedbackServiceImpl(repository, clock)
}
