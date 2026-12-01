package shuman.bsu.famcs.llmstub.completion.service

import org.springframework.stereotype.Component
import shuman.bsu.famcs.llmstub.completion.dto.ChatMessageDto
import shuman.bsu.famcs.llmstub.completion.model.StubRole
import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties
import kotlin.math.ceil

/**
 * Составляет ответ, который бот примет как настоящий: классификатор получает `RAG` (98% вопросов идут в RAG),
 * переписчик — последний вопрос пользователя без изменений (поиск идёт по реальному вопросу),
 * генератор — текст правдоподобной длины без фразы «не нашёл».
 */
@Component
class ReplyComposer(
    properties: StubProperties,
) {
    private val reply = properties.reply

    /**
     * @param role роль запроса.
     * @param messages сообщения запроса: переписчик возвращает последнее сообщение пользователя.
     * @return текст ответа.
     */
    fun compose(
        role: StubRole,
        messages: List<ChatMessageDto>,
    ): String = when (role) {
        StubRole.CLASSIFIER -> {
            "RAG"
        }

        StubRole.REWRITER -> {
            messages
                .lastOrNull { it.role == "user" }
                ?.content
                ?.trim()
                .orEmpty()
                .ifEmpty { "вопрос" }
        }

        StubRole.SUMMARIZER -> {
            "Пользователь спрашивал о факультете."
        }

        StubRole.GENERATOR, StubRole.CHAT -> {
            filler(reply.answerChars)
        }
    }

    /**
     * Грубая оценка токенов по длине текста, как у бота: точный счёт заглушке не нужен, нужен порядок величины для лимита TPM.
     *
     * @param text текст запроса или ответа.
     */
    fun tokens(text: String): Int = ceil(text.length / reply.charsPerToken).toInt()

    /**
     * Текст заданной длины из пронумерованных фраз. Номер делает каждую фразу разной: повтор одной фразы бот отбраковал бы
     * как зацикленный ответ (bot.llm.reply-validation: хвост 80 знаков, 4 повтора) и ушёл бы в повторы и резерв.
     */
    private fun filler(chars: Int): String = generateSequence(1) { it + 1 }
        .map { "Пункт $it ответа заглушки о факультете прикладной математики и информатики. " }
        .runningFold("") { text, sentence -> text + sentence }
        .first { it.length >= chars }
        .take(chars)
        .trimEnd()
}
