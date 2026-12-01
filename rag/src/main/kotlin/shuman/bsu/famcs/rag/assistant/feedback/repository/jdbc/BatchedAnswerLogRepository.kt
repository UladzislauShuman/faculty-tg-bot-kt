package shuman.bsu.famcs.rag.assistant.feedback.repository.jdbc

import shuman.bsu.famcs.rag.assistant.feedback.model.AnswerLogEntry
import shuman.bsu.famcs.rag.assistant.feedback.repository.AnswerLogRepository
import shuman.bsu.famcs.rag.platform.identifier.AnswerId
import shuman.bsu.famcs.rag.platform.runtime.RequestBatcher

/** Объединяет записи журнала от разных вопросов и возвращает идентификатор каждой записи. */
class BatchedAnswerLogRepository(
    private val batcher: RequestBatcher<AnswerLogEntry, AnswerId>,
) : AnswerLogRepository, AutoCloseable {
    override suspend fun append(entry: AnswerLogEntry): AnswerId = batcher.submit(entry)

    override fun close() {
        batcher.close()
    }
}
