package shuman.bsu.famcs.rag.api

import shuman.bsu.famcs.rag.api.model.RagReply
import shuman.bsu.famcs.rag.api.model.RagRequest

/** null означает, что вопрос записан и ответ будет доставлен отдельно. */
fun interface QuestionInbox {
    suspend fun submit(request: RagRequest): RagReply?
}
