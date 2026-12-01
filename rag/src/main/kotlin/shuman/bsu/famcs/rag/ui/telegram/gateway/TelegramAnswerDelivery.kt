package shuman.bsu.famcs.rag.ui.telegram.gateway

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import shuman.bsu.famcs.rag.api.AnswerDelivery
import shuman.bsu.famcs.rag.api.DeliveryBlocked
import shuman.bsu.famcs.rag.api.UserService
import shuman.bsu.famcs.rag.api.model.RATING_RANGE
import shuman.bsu.famcs.rag.platform.identifier.ChatId
import shuman.bsu.famcs.rag.platform.identifier.TelegramId
import shuman.bsu.famcs.rag.platform.text.Templates
import shuman.bsu.famcs.rag.ui.telegram.configuration.properties.TelegramProperties
import shuman.bsu.famcs.rag.ui.telegram.exception.UserBlockedBotException
import shuman.bsu.famcs.rag.ui.telegram.handler.reply.CallbackData
import shuman.bsu.famcs.rag.ui.telegram.handler.reply.TypingIndicator
import shuman.bsu.famcs.rag.ui.telegram.model.Button
import shuman.bsu.famcs.rag.ui.telegram.util.TextSplitter

@Component
@ConditionalOnProperty(prefix = "bot.telegram", name = ["enabled"], havingValue = "true")
class TelegramAnswerDelivery(
    private val gateway: TelegramGateway,
    private val users: UserService,
    private val settings: TelegramProperties,
) : AnswerDelivery {
    private val typing = TypingIndicator(gateway, settings)

    override suspend fun duringProcessing(chat: ChatId, work: suspend () -> Unit) = typing.during(chat, work)

    override suspend fun sendPart(chat: ChatId, text: String, answerId: Long?, part: Int): Boolean {
        val parts = TextSplitter.split(text, settings.messageMaxChars)
        val last = part == parts.lastIndex
        val buttons = if (last && answerId != null) {
            RATING_RANGE.map {
                Button(Templates.fill(settings.ratingLabel, "n" to it.toString()), "${CallbackData.RATE}$answerId:$it")
            }
        } else {
            emptyList()
        }
        try {
            gateway.sendOnce(chat, parts[part], buttons)
        } catch (e: UserBlockedBotException) {
            users.markBlocked(TelegramId(chat.value))
            throw DeliveryBlocked()
        }
        return last
    }
}
