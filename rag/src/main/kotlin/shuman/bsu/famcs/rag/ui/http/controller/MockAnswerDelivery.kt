package shuman.bsu.famcs.rag.ui.http.controller

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.stereotype.Component
import shuman.bsu.famcs.rag.api.AnswerDelivery
import shuman.bsu.famcs.rag.platform.identifier.ChatId

/** Приёмник готового ответа только для изолированного HTTP-стенда без Telegram. */
@Component
@ConditionalOnExpression("\${bot.jobs.mock-delivery:false} and !\${bot.telegram.enabled:false} and \${bot.http.enabled:false}")
class MockAnswerDelivery : AnswerDelivery {
    override suspend fun sendPart(chat: ChatId, text: String, answerId: Long?, part: Int) = true
}
