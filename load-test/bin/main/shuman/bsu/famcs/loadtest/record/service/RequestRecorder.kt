package shuman.bsu.famcs.loadtest.record.service

import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Path

/**
 * Пишет итог каждого запроса в `requests.csv` и держит их в памяти для сводки (прогон — тысячи строк, не миллионы).
 * Gatling вызывает [record] из многих потоков, поэтому запись под замком. Файл пишется сразу: оборванный прогон тоже можно разобрать.
 *
 * @param file путь к `requests.csv`.
 */
class RequestRecorder(
    file: Path,
) : AutoCloseable {
    private val writer: BufferedWriter = Files.newBufferedWriter(file)
    private val records = mutableListOf<RequestRecord>()
    private val lock = Any()

    init {
        writer.write(HEADER)
        writer.newLine()
    }

    /** Добавляет итог запроса. */
    fun record(record: RequestRecord) = synchronized(lock) {
        records += record
        writer.write(record.toCsv())
        writer.newLine()
        writer.flush()
    }

    /** Снимок записанных итогов. */
    fun snapshot(): List<RequestRecord> = synchronized(lock) { records.toList() }

    override fun close() = synchronized(lock) { writer.close() }

    /** Строка CSV: пустое поле — значения нет. */
    private fun RequestRecord.toCsv(): String = listOf(
        sentAtMs,
        userId,
        kind,
        step,
        httpStatus,
        botStatus,
        latencyMs,
        botElapsedMs,
        queueMs,
        searchMs,
        rerankMs,
        generationMs,
        route,
        tokensIn,
        tokensOut,
    ).joinToString(",") { it?.toString().orEmpty() }

    private companion object {
        const val HEADER = "sent_at_ms,user_id,kind,step,http_status,bot_status,latency_ms,bot_elapsed_ms," +
            "queue_ms,search_ms,rerank_ms,generation_ms,route,tokens_in,tokens_out"
    }
}
