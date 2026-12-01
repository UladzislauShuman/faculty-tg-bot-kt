package shuman.bsu.famcs.rag.api

import shuman.bsu.famcs.rag.platform.identifier.ChatId

/** Отправляет одну часть сохранённого ответа. true означает, что это последняя часть. */
fun interface AnswerDelivery {
    suspend fun duringProcessing(chat: ChatId, work: suspend () -> Unit) = work()

    suspend fun sendPart(chat: ChatId, text: String, answerId: Long?, part: Int): Boolean
}
