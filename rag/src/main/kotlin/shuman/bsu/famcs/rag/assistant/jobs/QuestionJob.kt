package shuman.bsu.famcs.rag.assistant.jobs

import shuman.bsu.famcs.rag.platform.identifier.ChatId
import shuman.bsu.famcs.rag.platform.identifier.TelegramId
import java.time.Instant

/** attempt служит поколением аренды: прежний обработчик больше не может завершить работу. */
class QuestionJob(
    val id: Long,
    val user: TelegramId,
    val chat: ChatId,
    val question: String,
    val accepted: Instant,
    val attempt: Int,
)
