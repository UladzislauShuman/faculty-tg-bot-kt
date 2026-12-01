package shuman.bsu.famcs.rag.assistant.pipeline.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import shuman.bsu.famcs.rag.assistant.dialog.rewriter.QueryRewriter
import shuman.bsu.famcs.rag.assistant.dialog.service.ContextManager
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.handler.IntentHandler
import shuman.bsu.famcs.rag.assistant.intent.model.HandlerInput
import shuman.bsu.famcs.rag.assistant.intent.model.HandlerOutput
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.pipeline.model.PipelineResult
import shuman.bsu.famcs.rag.llm.exception.LlmUnavailableException
import shuman.bsu.famcs.rag.platform.identifier.TelegramId
import shuman.bsu.famcs.rag.platform.metrics.timed
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

private val log = KotlinLogging.logger {}

/**
 * Явный оркестратор обработки вопроса: контекст → переформулирование → классификатор → обработчик ветки.
 *
 * Порядок шагов виден в одном месте и меняется правкой этого класса, без графа и скрытых переходов (решение автора:
 * простота и наглядность важнее гибкости фреймворка). Каждый шаг за интерфейсом, поэтому подменяется для эксперимента.
 * Классификатор стоит после переформулирования: он видит самостоятельный вопрос, а не «а там какой балл?».
 * Если RAG не нашёл ответа и задан [noInfoAnswer], тот же вопрос получает общий ответ: переход записан здесь, а не в ветке RAG,
 * чтобы ветки не знали друг о друге.
 *
 * @property noInfoAnswer обработчик общего ответа после «не нашёл» (свой промпт, не промпт ветки GENERAL: тот на вопросы о ФПМИ
 *   велит отказывать, а после «не нашёл» сюда приходят как раз они); `null` — перехода нет.
 * @property fallbackPrefix начало общего ответа после «не нашёл».
 */
class AnswerPipeline(
    private val contexts: ContextManager,
    private val rewriter: QueryRewriter,
    private val classifier: IntentClassifier,
    handlers: List<IntentHandler>,
    private val meters: MeterRegistry,
    private val noInfoAnswer: IntentHandler? = null,
    private val fallbackPrefix: String = "",
) {
    private val handlers: Map<Intent, IntentHandler> = handlers.associateBy { it.intent }

    init {
        val missing = Intent.entries.filter { it !in this.handlers }
        require(missing.isEmpty()) { "Нет обработчиков для веток: $missing" }
        require(handlers.size == this.handlers.size) { "Для одной ветки задано несколько обработчиков" }
    }

    /**
     * Прогоняет вопрос по шагам: контекст диалога, переформулирование, выбор ветки, обработчик ветки.
     * Время каждого шага пишется в метрику `bot.stage`.
     *
     * @param userId Telegram ID автора вопроса.
     * @param question текст вопроса как его написал пользователь.
     * @return итог: выбранная ветка, текст ответа, источники, признак «в базе нет ответа» и контекст для записи.
     */
    suspend fun run(
        userId: TelegramId,
        question: String,
    ): PipelineResult {
        val context = meters.timed("bot.stage", "stage", "context") { contexts.open(userId) }
        val query = meters.timed("bot.stage", "stage", "rewrite") { rewriter.rewrite(question, context) }
        val intent = meters.timed("bot.stage", "stage", "classify") { classifier.classify(query) }
        log.debug { "Ветка: $intent (переформулировано: ${query != question})" }
        val input = HandlerInput(question = question, query = query, context = context)
        val output = meters.timed("bot.stage", "stage", "handle.${intent.name.lowercase()}") { handlers.getValue(intent).handle(input) }
        val fallback = noInfoAnswer.takeIf { intent == Intent.RAG && output.noInfo }
        val final = if (fallback != null) generalAfterNoInfo(fallback, input, output) else output
        return PipelineResult(context = context, intent = intent, query = query, output = final)
    }

    /**
     * Общий ответ после «не нашёл»: текст начинается с пометки, что в документах ответа нет, дальше общий совет без фактов о факультете.
     * Признак «не нашёл» сохраняется: вопрос считается в пробелах знаний, под ответом остаются близкие страницы.
     *
     * @param handler обработчик общего ответа.
     * @param input вход обработчиков.
     * @param noInfo ответ ветки RAG «не нашёл».
     */
    private suspend fun generalAfterNoInfo(
        handler: IntentHandler,
        input: HandlerInput,
        noInfo: HandlerOutput,
    ): HandlerOutput {
        val started = TimeSource.Monotonic.markNow()
        // Общий ответ — необязательная добавка: если модели недоступны, человек всё равно получает «не нашёл» с близкими страницами.
        val general = try {
            meters.timed("bot.stage", "stage", "handle.no_info_general") { handler.handle(input) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmUnavailableException) {
            log.warn { "Общий ответ после «не нашёл» не получен, остаётся ответ «не нашёл»: ${e.message}" }
            return noInfo
        }
        return noInfo.copy(
            text = "$fallbackPrefix\n\n${general.text}",
            provider = general.provider,
            model = general.model,
            generationMillis = noInfo.generationMillis + started.elapsedNow().inWholeMilliseconds,
            fallback = Intent.GENERAL,
        )
    }
}
