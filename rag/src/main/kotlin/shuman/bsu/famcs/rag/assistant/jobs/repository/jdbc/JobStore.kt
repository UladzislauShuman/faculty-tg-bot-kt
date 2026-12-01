package shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import shuman.bsu.famcs.rag.api.model.AnswerStatus
import shuman.bsu.famcs.rag.api.model.RagReply
import shuman.bsu.famcs.rag.api.model.RagRequest
import shuman.bsu.famcs.rag.api.model.RejectionReason
import shuman.bsu.famcs.rag.assistant.configuration.properties.BotMessagesProperties
import shuman.bsu.famcs.rag.assistant.configuration.properties.JobProperties
import shuman.bsu.famcs.rag.assistant.jobs.QuestionJob
import shuman.bsu.famcs.rag.platform.configuration.properties.ConsentProperties
import shuman.bsu.famcs.rag.platform.database.Database
import shuman.bsu.famcs.rag.platform.identifier.AnswerId
import shuman.bsu.famcs.rag.platform.identifier.ChatId
import shuman.bsu.famcs.rag.platform.identifier.TelegramId

@Repository
class JobStore(
    private val db: Database,
    private val settings: JobProperties,
    private val consent: ConsentProperties,
    private val messages: BotMessagesProperties,
) {
    suspend fun duplicate(id: Long): Boolean = db.query {
        it
            .sql("SELECT EXISTS (SELECT FROM processed_update WHERE update_id=?)")
            .param(id)
            .query(Boolean::class.java)
            .single()
    }

    suspend fun busy(user: TelegramId): Boolean = db.query {
        it
            .sql("SELECT EXISTS (SELECT FROM question_job WHERE user_id=?)")
            .param(user.value)
            .query(Boolean::class.java)
            .single()
    }

    /** Маркер повтора и место в очереди фиксируются вместе. Блокировка короткая и только для входа. */
    suspend fun admit(request: RagRequest, text: String?, rejection: RagReply?): RagReply? = db.transaction { jdbc ->
        val fresh = jdbc
            .sql(
                "INSERT INTO processed_update(update_id,received_at) VALUES (?,now()) ON CONFLICT DO NOTHING",
            ).param(request.updateId.value)
            .update()
        if (fresh == 0) return@transaction RagReply.silent(RejectionReason.DUPLICATE)
        if (rejection != null) return@transaction rejection
        val allowed = jdbc
            .sql("SELECT telegram_id FROM app_user WHERE telegram_id=? AND consent_version=? FOR UPDATE")
            .param(request.userId.value)
            .param(consent.version)
            .query(Long::class.java)
            .list()
            .isNotEmpty()
        if (!allowed) {
            return@transaction RagReply(
                AnswerStatus.REJECTED,
                messages.consentRequired,
                rejection = RejectionReason.CONSENT_REQUIRED,
            )
        }
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('question_job:admission'))").query { _, _ -> true }.single()
        if (jdbc.sql("SELECT count(*) FROM question_job").query(Int::class.java).single() >= settings.capacity) {
            return@transaction RagReply(AnswerStatus.OVERLOADED, messages.overloaded)
        }
        val inserted = jdbc
            .sql("INSERT INTO question_job(update_id,user_id,chat_id,question) VALUES (?,?,?,?) ON CONFLICT DO NOTHING")
            .param(request.updateId.value)
            .param(request.userId.value)
            .param(request.chatId.value)
            .param(requireNotNull(text))
            .update()
        if (inserted == 0) RagReply(AnswerStatus.RATE_LIMITED, messages.busy) else null
    }

    /** Из готовых вопросов сначала резервируем старейшие по времени приёма. */
    suspend fun claim(stage: String, limit: Int): List<QuestionJob> = db.query { jdbc ->
        val priority = if (stage == "process") "accepted_at" else "available_at"
        jdbc
            .sql(
                """
            WITH picked AS (
                SELECT update_id, $priority AS priority_at FROM question_job
                WHERE stage=? AND available_at<=now()
                ORDER BY priority_at, update_id LIMIT ? FOR UPDATE SKIP LOCKED
            ), claimed AS (
                UPDATE question_job j SET attempt=attempt+1, available_at=now()+ (? * interval '1 millisecond')
                FROM picked WHERE j.update_id=picked.update_id RETURNING j.*, picked.priority_at
            )
            SELECT * FROM claimed ORDER BY priority_at, update_id
                """.trimIndent(),
            ).param(stage)
            .param(limit)
            .param(settings.lease.toMillis())
            .query { r, _ ->
                QuestionJob(
                    r.getLong("update_id"),
                    TelegramId(r.getLong("user_id")),
                    ChatId(r.getLong("chat_id")),
                    r.getString("question"),
                    r.getTimestamp("accepted_at").toInstant(),
                    r.getInt("attempt"),
                )
            }.list()
    }

    suspend fun finish(job: QuestionJob, text: String, record: (JdbcClient) -> AnswerId?): Boolean = db.transaction { jdbc ->
        jdbc
            .sql("SELECT telegram_id FROM app_user WHERE telegram_id=? FOR UPDATE")
            .param(job.user.value)
            .query(Long::class.java)
            .list()
        val updated = jdbc
            .sql(
                "UPDATE question_job SET stage='deliver',attempt=0,available_at=now() WHERE update_id=? AND stage='process' AND attempt=?",
            ).param(job.id)
            .param(job.attempt)
            .update()
        if (updated == 0) return@transaction false
        val id = record(jdbc)
        jdbc
            .sql("INSERT INTO answer_outbox(update_id,answer_text,answer_id) VALUES (?,?,?)")
            .param(job.id)
            .param(text)
            .param(id?.value)
            .update()
        true
    }

    data class Delivery(val text: String, val answerId: Long?, val part: Int)

    suspend fun delivery(job: QuestionJob): Delivery? = db.query {
        it
            .sql(
                """
                WITH renewed AS (
                    UPDATE question_job SET available_at=now()+(? * interval '1 millisecond')
                    WHERE update_id=? AND stage='deliver' AND attempt=? RETURNING update_id
                )
                SELECT o.* FROM answer_outbox o JOIN renewed USING(update_id)
                """.trimIndent(),
            ).param(settings.lease.toMillis())
            .param(job.id)
            .param(job.attempt)
            .query { r, _ ->
                Delivery(r.getString("answer_text"), r.getObject("answer_id", Long::class.javaObjectType), r.getInt("next_part"))
            }.optional()
            .orElse(null)
    }

    /** Снимает аренду только у текущего владельца задания. */
    suspend fun retry(job: QuestionJob, stage: String, after: java.time.Duration): Boolean =
        db.query {
            it
                .sql(
                    """UPDATE question_job SET available_at=now() + (? * interval '1 millisecond')
                WHERE update_id=? AND stage=? AND attempt=?""",
                ).param(after.toMillis())
                .param(job.id)
                .param(stage)
                .param(job.attempt)
                .update() == 1
        }

    suspend fun advance(job: QuestionJob, part: Int, last: Boolean): Boolean = db.transaction { jdbc ->
        val valid = jdbc
            .sql("SELECT update_id FROM question_job WHERE update_id=? AND stage='deliver' AND attempt=? FOR UPDATE")
            .param(job.id)
            .param(job.attempt)
            .query(Long::class.java)
            .list()
            .isNotEmpty()
        if (!valid) return@transaction false
        if (last) {
            jdbc.sql("DELETE FROM question_job WHERE update_id=?").param(job.id).update() == 1
        } else {
            jdbc
                .sql(
                    "UPDATE answer_outbox SET next_part=? WHERE update_id=? AND next_part=?",
                ).param(part + 1)
                .param(job.id)
                .param(part)
                .update() == 1
        }
    }
}
