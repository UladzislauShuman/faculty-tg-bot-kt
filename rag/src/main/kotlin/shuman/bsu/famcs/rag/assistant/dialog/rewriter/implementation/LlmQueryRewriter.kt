package shuman.bsu.famcs.rag.assistant.dialog.rewriter.implementation

import io.github.oshai.kotlinlogging.KotlinLogging
import shuman.bsu.famcs.rag.assistant.dialog.model.DialogContext
import shuman.bsu.famcs.rag.assistant.dialog.rewriter.QueryRewriter
import shuman.bsu.famcs.rag.assistant.dialog.service.toMessages
import shuman.bsu.famcs.rag.llm.exception.LlmUnavailableException
import shuman.bsu.famcs.rag.llm.model.LlmRequest
import shuman.bsu.famcs.rag.llm.model.LlmRole
import shuman.bsu.famcs.rag.llm.service.LlmClient
import shuman.bsu.famcs.rag.platform.text.PromptLibrary
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import kotlin.coroutines.cancellation.CancellationException

private val log = KotlinLogging.logger {}

/**
 * Переформулирование вопроса моделью с ролью REWRITER: «а там какой балл?» превращается в самостоятельный запрос.
 * При любом сбое модели возвращается исходный вопрос: поиск ухудшится, но ответ будет.
 * Ответ модели — строка запроса или (профиль промптов `v3-rewrite`) объект JSON `{"reason", "topic_switch", "query"}`:
 * короткое обоснование перед запросом улучшает переписывание (LLM4CS, `docs/Исследования/2026-10-26 Переписывание запросов и BM25 в Qdrant.md`).
 *
 * @property llm клиент моделей.
 * @property prompts библиотека промптов.
 * @property onlyWithHistory переформулировать только при наличии истории.
 * @property maxChars предельная длина результата.
 */
class LlmQueryRewriter(
    private val llm: LlmClient,
    private val prompts: PromptLibrary,
    /** `true` — переформулировать, только когда есть история (первый вопрос уже самостоятелен и не стоит токенов). */
    private val onlyWithHistory: Boolean,
    /** Ответ длиннее считается сбоем: модель начала отвечать на вопрос вместо переформулировки. */
    private val maxChars: Int,
) : QueryRewriter {
    override suspend fun rewrite(
        question: String,
        context: DialogContext,
    ): String {
        if (onlyWithHistory && !context.hasMemory) return question

        val messages = context.toMessages(prompts.render("rewrite-system"), question)
        val rewritten = try {
            llm.complete(LlmRequest(LlmRole.REWRITER, messages)).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmUnavailableException) {
            log.warn { "Переформулировка не удалась, ищем по исходному вопросу: ${e.message}" }
            return question
        }
        return clean(rewritten) ?: question.also { log.warn { "Переформулировка отброшена: пустой или слишком длинный ответ модели" } }
    }

    /** Убирает кавычки и пробелы вокруг ответа. `null`, если ответ пустой или похож на развёрнутый ответ вместо запроса. */
    private fun clean(raw: String): String? {
        // Ответ-JSON без запроса — сбой: в поиск не должен уйти сам JSON.
        val candidate = if (JSON_OBJECT.containsMatchIn(raw)) fromJson(raw) ?: return null else raw
        val text = candidate.trim().trim('"', '\'', '«', '»').trim()
        return text.takeIf { it.isNotEmpty() && it.length <= maxChars }
    }

    /**
     * Запрос из ответа-JSON: поле `query`. В журнал идёт только признак смены темы: обоснование пересказывает вопрос и историю.
     * `null`, если JSON не разобран или в нём нет запроса.
     */
    private fun fromJson(raw: String): String? {
        val body = JSON_OBJECT.find(raw)?.value ?: return null
        return try {
            val tree = mapper.readTree(body)
            log.debug { "Переформулировка: смена темы ${tree["topic_switch"]?.asString()}" }
            tree["query"]?.takeUnless { it.isNull }?.asString()
        } catch (e: JacksonException) {
            log.debug { "Ответ переписчика похож на JSON, но не разобран: ${e.javaClass.simpleName}" }
            null
        }
    }

    private companion object {
        val mapper: JsonMapper = JsonMapper()
        val JSON_OBJECT = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
    }
}
