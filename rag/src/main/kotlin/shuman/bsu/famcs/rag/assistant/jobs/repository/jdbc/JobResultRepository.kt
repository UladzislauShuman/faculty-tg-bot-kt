package shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc

import org.springframework.stereotype.Repository
import shuman.bsu.famcs.rag.api.model.AnswerStatus
import shuman.bsu.famcs.rag.assistant.dialog.repository.jdbc.ConversationRepositoryJdbcImpl
import shuman.bsu.famcs.rag.assistant.feedback.model.AnswerLogEntry
import shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc.AnswerLogRepositoryJdbcImpl
import shuman.bsu.famcs.rag.assistant.jobs.QuestionJob
import shuman.bsu.famcs.rag.assistant.limit.repository.jdbc.UsageRepositoryJdbcImpl
import shuman.bsu.famcs.rag.assistant.pipeline.model.PipelineResult
import shuman.bsu.famcs.rag.llm.model.TokenUsage
import shuman.bsu.famcs.rag.platform.database.Database
import shuman.bsu.famcs.rag.platform.privacy.UserHasher
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/** Сохраняет итог RAG вместе с переходом задания к доставке в одной транзакции. */
@Repository
class JobResultRepository(
    private val store: JobStore,
    private val hasher: UserHasher,
    private val clock: Clock,
    db: Database,
) {
    private val dialogs = ConversationRepositoryJdbcImpl(db)
    private val answers = AnswerLogRepositoryJdbcImpl(db)
    private val usage = UsageRepositoryJdbcImpl(db, hasher)

    suspend fun answer(job: QuestionJob, text: String, tokens: TokenUsage, result: PipelineResult): Boolean {
        val output = result.output
        val now = clock.instant()
        return store.finish(job, text) { jdbc ->
            val messageId = dialogs.appendExchange(jdbc, result.context.sessionId, job.question, output.text, now)
            val id = answers.append(
                jdbc,
                AnswerLogEntry(
                    messageId,
                    hasher.hash(job.user),
                    result.query,
                    result.intent,
                    if (output.noInfo) AnswerStatus.NO_INFO else AnswerStatus.ANSWERED,
                    output.noInfo,
                    output.sources.map { it.url },
                    output.provider,
                    output.model,
                    tokens.inputTokens,
                    tokens.outputTokens,
                    Duration.between(job.accepted, now).toMillis().toInt(),
                    now,
                ),
            )
            usage.recordMessage(jdbc, job.user, LocalDate.now(clock), tokens.totalTokens.toLong())
            id
        }
    }
}
