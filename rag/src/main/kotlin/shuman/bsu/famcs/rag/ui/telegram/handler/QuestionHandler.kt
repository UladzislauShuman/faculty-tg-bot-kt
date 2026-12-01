package shuman.bsu.famcs.rag.ui.telegram.handler

import shuman.bsu.famcs.rag.api.QuestionInbox
import shuman.bsu.famcs.rag.api.model.RagRequest
import shuman.bsu.famcs.rag.api.model.RejectionReason
import shuman.bsu.famcs.rag.ui.telegram.configuration.properties.TelegramProperties
import shuman.bsu.famcs.rag.ui.telegram.handler.reply.ConsentPrompt
import shuman.bsu.famcs.rag.ui.telegram.handler.reply.ReplySender
import shuman.bsu.famcs.rag.ui.telegram.model.IncomingMessage
import shuman.bsu.famcs.rag.ui.telegram.util.TextSplitter

/** Сохраняет вопрос и возвращает пользователю причину отказа, если приём невозможен. */
class QuestionHandler(
    private val inbox: QuestionInbox,
    private val sender: ReplySender,
    private val consentPrompt: ConsentPrompt,
    private val properties: TelegramProperties,
) {
    suspend fun handle(message: IncomingMessage) {
        val request = RagRequest(message.userId, message.chatId, message.updateId, message.text, message.sentAt)
        val rejection = inbox.submit(request) ?: return
        if (!rejection.deliverable) return
        if (rejection.rejection == RejectionReason.CONSENT_REQUIRED) {
            consentPrompt.show(message.chatId)
            return
        }
        for (part in TextSplitter.split(rejection.text, properties.messageMaxChars)) sender.send(message.chatId, part)
    }
}
