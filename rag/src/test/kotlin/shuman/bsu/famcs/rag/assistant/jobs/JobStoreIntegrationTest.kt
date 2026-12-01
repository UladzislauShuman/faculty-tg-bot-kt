package shuman.bsu.famcs.rag.assistant.jobs

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import shuman.bsu.famcs.rag.api.model.RagRequest
import shuman.bsu.famcs.rag.api.model.RejectionReason
import shuman.bsu.famcs.rag.assistant.configuration.properties.JobProperties
import shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc.JobStore
import shuman.bsu.famcs.rag.platform.identifier.ChatId
import shuman.bsu.famcs.rag.platform.identifier.TelegramId
import shuman.bsu.famcs.rag.platform.identifier.UpdateId
import shuman.bsu.famcs.rag.testsupport.TestPostgres
import shuman.bsu.famcs.rag.testsupport.TestRag
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
@Testcontainers
class JobStoreIntegrationTest {
    companion object {
        @Container
        @JvmStatic
        val postgres = TestPostgres.container()
    }

    @Test
    fun `старый отложенный вопрос снова первый после окончания паузы`() = runBlocking<Unit> {
        val db = TestPostgres.database(postgres)
        val minute = Duration.ofMinutes(1)
        val store = JobStore(db, JobProperties(10, 2, 2, 3, minute, minute, minute), TestRag.consent, TestRag.messages)
        db.query { jdbc ->
            for (id in listOf(456, 457)) {
                jdbc
                    .sql("INSERT INTO app_user(telegram_id,consent_version,last_seen_at,created_at) VALUES (?,?,now(),now())")
                    .param(id)
                    .param(TestRag.consent.version)
                    .update()
            }
            jdbc
                .sql(
                    """
                    INSERT INTO question_job(update_id,user_id,chat_id,question,accepted_at,available_at,attempt) VALUES
                    (21,456,456,'старый',now()-interval '1 hour',now()-interval '1 hour',4),
                    (20,457,457,'новый',now()-interval '2 minutes',now()-interval '2 minutes',0)
                    """.trimIndent(),
                ).update()
        }

        val old = store.claim("process", 1).single()
        assertEquals(21L, old.id)
        assertEquals(5, old.attempt)
        assertTrue(store.retry(old, "process", minute))
        val newer = store.claim("process", 1).single()
        assertEquals(20L, newer.id)
        assertTrue(store.retry(newer, "process", Duration.ZERO))
        db.query {
            it.sql("UPDATE question_job SET available_at=now()-interval '1 millisecond' WHERE update_id=21").update()
            it.sql("UPDATE question_job SET available_at=now()-interval '1 second' WHERE update_id=20").update()
        }
        assertEquals(listOf(21L, 20L), store.claim("process", 2).map { it.id })
        assertFalse(store.retry(old, "process", Duration.ZERO))
        db.query { it.sql("DELETE FROM question_job WHERE update_id IN (20,21)").update() }
    }

    @Test
    fun `повтор апдейта смена владельца и возобновление доставки`() = runBlocking<Unit> {
        val db = TestPostgres.database(postgres)
        val minute = Duration.ofMinutes(1)
        val store = JobStore(db, JobProperties(10, 2, 2, 3, minute, minute, minute), TestRag.consent, TestRag.messages)
        val request = RagRequest(TelegramId(123), ChatId(123), UpdateId(1), "вопрос", Instant.now())
        db.query {
            it
                .sql("INSERT INTO app_user(telegram_id,consent_version,last_seen_at,created_at) VALUES (123,?,now(),now())")
                .param(TestRag.consent.version)
                .update()
        }
        val replies = List(2) { async { store.admit(request, request.text, null) } }.awaitAll()
        assertEquals(1, replies.count { it == null })
        assertEquals(RejectionReason.DUPLICATE, replies.filterNotNull().single().rejection)
        val first = store.claim("process", 1).single()
        assertTrue(store.claim("process", 1).isEmpty())
        store.retry(first, "process", Duration.ZERO)
        val next = store.claim("process", 1).single()
        assertFalse(store.finish(first, "устарело") { error("Старый владелец") })
        assertFailsWith<IllegalStateException> { store.finish(next, "ошибка записи") { error("Откат") } }
        assertTrue(store.claim("deliver", 1).isEmpty())
        assertTrue(store.finish(next, "готово") { null })
        val sender = store.claim("deliver", 1).single()
        assertEquals(TestRag.messages.busy, store.admit(request.copy(updateId = UpdateId(2)), request.text, null)?.text)
        assertTrue(store.advance(sender, 0, false))
        store.retry(sender, "deliver", Duration.ZERO)
        val resumed = store.claim("deliver", 1).single()
        assertFalse(store.advance(sender, 1, true))
        assertEquals(1, store.delivery(resumed)?.part)
        assertTrue(store.advance(resumed, 1, true))
        assertNull(store.admit(request.copy(updateId = UpdateId(3)), request.text, null))
    }
}
