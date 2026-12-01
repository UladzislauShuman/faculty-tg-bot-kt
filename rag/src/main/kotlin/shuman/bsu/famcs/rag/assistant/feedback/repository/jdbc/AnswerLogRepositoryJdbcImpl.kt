package shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc

import org.springframework.jdbc.core.simple.JdbcClient
import shuman.bsu.famcs.rag.assistant.feedback.model.AnswerLogEntry
import shuman.bsu.famcs.rag.assistant.feedback.repository.AnswerLogRepository
import shuman.bsu.famcs.rag.platform.database.Database
import shuman.bsu.famcs.rag.platform.identifier.AnswerId
import java.sql.Timestamp

/**
 * Реализация [AnswerLogRepository] на PostgreSQL (таблица `answer_log`).
 *
 * @property db доступ к базе.
 */
class AnswerLogRepositoryJdbcImpl(
    private val db: Database,
) : AnswerLogRepository {
    override suspend fun append(entry: AnswerLogEntry): AnswerId = db.query { jdbc -> append(jdbc, entry) }

    internal fun append(jdbc: JdbcClient, entry: AnswerLogEntry): AnswerId {
        val id = jdbc
            .sql(
                """
            INSERT INTO answer_log (message_id, user_hash, rewritten_query, route, status, no_info, doc_ids, provider, model,
                                    tokens_in, tokens_out, latency_ms, created_at)
            VALUES (:messageId, :hash, :query, :route, :status, :noInfo, :docs, :provider, :model, :tokensIn, :tokensOut, :latency, :at)
            RETURNING id
                """.trimIndent(),
            ).params(parameters(entry))
            .query(Long::class.java)
            .single()
        return AnswerId(id)
    }

    /** Записывает пакет одним SQL-запросом и возвращает идентификаторы в порядке входных записей. */
    suspend fun appendBatch(entries: List<AnswerLogEntry>): List<AnswerId> {
        if (entries.isEmpty()) return emptyList()
        if (entries.size == 1) return listOf(append(entries.single()))
        val values = entries.indices.joinToString(",\n") { i ->
            """
            ($i, nextval(CAST(pg_get_serial_sequence('answer_log', 'id') AS regclass)),
             CAST(:messageId_$i AS bigint), CAST(:hash_$i AS text), CAST(:query_$i AS text), CAST(:route_$i AS text),
             CAST(:status_$i AS text), CAST(:noInfo_$i AS boolean), CAST(:docs_$i AS text), CAST(:provider_$i AS text),
             CAST(:model_$i AS text), CAST(:tokensIn_$i AS integer), CAST(:tokensOut_$i AS integer),
             CAST(:latency_$i AS integer), CAST(:at_$i AS timestamptz))
            """.trimIndent()
        }
        val params = buildMap {
            entries.forEachIndexed { index, entry ->
                parameters(entry).forEach { (name, value) -> put("${name}_$index", value) }
            }
        }
        return db.query { jdbc ->
            jdbc
                .sql(
                    """
                    WITH input(ordinal, id, $COLUMNS) AS (VALUES $values),
                    inserted AS (
                        INSERT INTO answer_log (id, $COLUMNS)
                        SELECT id, $COLUMNS FROM input
                        RETURNING id
                    )
                    SELECT inserted.id FROM inserted JOIN input USING (id) ORDER BY input.ordinal
                    """.trimIndent(),
                ).params(params)
                .query(Long::class.java)
                .list()
                .map { AnswerId(checkNotNull(it)) }
        }
    }

    private fun parameters(entry: AnswerLogEntry): Map<String, Any?> = mapOf(
        "messageId" to entry.messageId,
        "hash" to entry.userHash.value,
        "query" to entry.query,
        "route" to (entry.route?.name ?: NO_ROUTE),
        "status" to entry.status.name,
        "noInfo" to entry.noInfo,
        "docs" to entry.sources.joinToString(" ").ifEmpty { null },
        "provider" to entry.provider,
        "model" to entry.model,
        "tokensIn" to entry.tokensIn,
        "tokensOut" to entry.tokensOut,
        "latency" to entry.latencyMs,
        "at" to Timestamp.from(entry.createdAt),
    )

    private companion object {
        const val COLUMNS = "message_id, user_hash, rewritten_query, route, status, no_info, doc_ids, provider, model, " +
            "tokens_in, tokens_out, latency_ms, created_at"

        /** Значение колонки `route` для вопросов, которые не дошли до классификатора. */
        const val NO_ROUTE = "NONE"
    }
}
