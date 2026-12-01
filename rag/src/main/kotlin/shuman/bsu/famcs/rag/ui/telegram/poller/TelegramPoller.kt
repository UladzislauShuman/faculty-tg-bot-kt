package shuman.bsu.famcs.rag.ui.telegram.poller

import dev.inmo.tgbotapi.bot.TelegramBot
import dev.inmo.tgbotapi.extensions.api.getUpdates
import dev.inmo.tgbotapi.extensions.utils.textContentOrNull
import dev.inmo.tgbotapi.types.chat.PrivateChat
import dev.inmo.tgbotapi.types.message.abstracts.ContentMessage
import dev.inmo.tgbotapi.types.queries.callback.MessageDataCallbackQuery
import dev.inmo.tgbotapi.types.update.CallbackQueryUpdate
import dev.inmo.tgbotapi.types.update.MessageUpdate
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.springframework.context.SmartLifecycle
import shuman.bsu.famcs.rag.platform.identifier.ChatId
import shuman.bsu.famcs.rag.platform.identifier.TelegramId
import shuman.bsu.famcs.rag.platform.identifier.UpdateId
import shuman.bsu.famcs.rag.platform.runtime.ApplicationScope
import shuman.bsu.famcs.rag.ui.telegram.handler.TelegramBotHandler
import shuman.bsu.famcs.rag.ui.telegram.model.IncomingCallback
import shuman.bsu.famcs.rag.ui.telegram.model.IncomingMessage
import shuman.bsu.famcs.rag.ui.telegram.security.TokenRedaction
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.toKotlinDuration
import dev.inmo.tgbotapi.types.UpdateId as TelegramUpdateId

private val log = KotlinLogging.logger {}

/**
 * Приём обновлений Telegram длинным опросом (бот сам забирает сообщения, входящий порт не нужен).
 *
 * Подтверждает обновления только после завершения приёма и записи вопроса.
 */
class TelegramPoller(
    private val bot: TelegramBot,
    private val handler: TelegramBotHandler,
    private val scope: ApplicationScope,
    private val pollTimeoutSeconds: Int,
    private val errorPause: Duration,
) : SmartLifecycle {
    @Volatile
    private var polling: Job? = null

    override fun start() {
        polling = scope.launch(CoroutineName("telegram-polling")) {
            var offset: TelegramUpdateId? = null
            while (true) {
                try {
                    for (update in bot.getUpdates(
                        offset = offset,
                        timeout = pollTimeoutSeconds,
                        allowed_updates = listOf("message", "callback_query"),
                    )) {
                        when (update) {
                            is MessageUpdate -> dispatchMessage(update)
                            is CallbackQueryUpdate -> dispatchCallback(update)
                            else -> Unit
                        }
                        offset = TelegramUpdateId(update.updateId.long + 1)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn { "Приём Telegram приостановлен: ${TokenRedaction.describe(e)}" }
                    delay(errorPause.toKotlinDuration())
                }
            }
        }
        log.info { "Приём обновлений Telegram запущен" }
    }

    override fun stop() {
        runBlocking { polling?.cancelAndJoin() }
        log.info { "Приём обновлений Telegram остановлен" }
    }

    override fun isRunning() = polling?.isActive == true

    /** Останавливается раньше базы данных и пула соединений, чтобы не принимать новые сообщения при закрытии. */
    override fun getPhase() = Int.MAX_VALUE

    /**
     * Превращает обновление библиотеки с сообщением в [IncomingMessage] и передаёт обработчику.
     * Всё, что пришло не из личного чата (группы, каналы), пропускается: бот работает только в личных диалогах.
     *
     * @param update обновление Telegram.
     */
    private suspend fun dispatchMessage(update: MessageUpdate) {
        val message = update.data as? ContentMessage<*> ?: return
        val chat = message.chat as? PrivateChat ?: return
        val incoming = IncomingMessage(
            updateId = UpdateId(update.updateId.long),
            userId = TelegramId(chat.id.chatId.long),
            chatId = ChatId(chat.id.chatId.long),
            text = message.content.textContentOrNull()?.text,
            sentAt = Instant.ofEpochMilli(message.date.unixMillisLong),
        )
        handler.onMessage(incoming)
    }

    /**
     * Превращает нажатие кнопки в [IncomingCallback] и передаёт обработчику.
     *
     * @param update обновление Telegram.
     */
    private suspend fun dispatchCallback(update: CallbackQueryUpdate) {
        val query = update.data as? MessageDataCallbackQuery ?: return
        val message = query.message
        val incoming = IncomingCallback(
            updateId = UpdateId(update.updateId.long),
            callbackId = query.id.string,
            userId = TelegramId(query.user.id.chatId.long),
            chatId = ChatId(message.chat.id.chatId.long),
            messageId = message.messageId.long,
            data = query.data,
        )
        handler.onCallback(incoming)
    }
}
