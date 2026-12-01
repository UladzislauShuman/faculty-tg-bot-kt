package shuman.bsu.famcs.llmstub.completion.service

import org.springframework.stereotype.Component
import shuman.bsu.famcs.llmstub.completion.dto.ChatMessageDto
import shuman.bsu.famcs.llmstub.completion.model.StubRole
import shuman.bsu.famcs.llmstub.configuration.properties.StubProperties

/**
 * Узнаёт роль бота по тексту промпта. Бот не передаёт роль в запросе, а промпты у ролей разные:
 * достаточно нескольких слов из начала каждого промпта (список — в `stub.markers`).
 */
@Component
class RoleDetector(
    properties: StubProperties,
) {
    private val markers = properties.markers

    /**
     * @param messages сообщения запроса.
     * @return первая роль из [StubRole], чей признак встретился в тексте; без совпадений — [StubRole.CHAT].
     */
    fun detect(messages: List<ChatMessageDto>): StubRole {
        val text = messages.joinToString("\n") { it.content.orEmpty() }
        return StubRole.entries.firstOrNull { role -> markers[role].orEmpty().any { text.contains(it, ignoreCase = true) } }
            ?: StubRole.CHAT
    }
}
