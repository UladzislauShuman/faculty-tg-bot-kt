package shuman.bsu.famcs.rag.assistant.intent.generator.implementation

import shuman.bsu.famcs.rag.assistant.dialog.model.DialogContext
import shuman.bsu.famcs.rag.assistant.dialog.service.toMessages
import shuman.bsu.famcs.rag.assistant.intent.generator.AnswerGenerator
import shuman.bsu.famcs.rag.assistant.intent.generator.model.GeneratedAnswer
import shuman.bsu.famcs.rag.knowledge.chunking.ChunkContext
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.RetrievedPassage
import shuman.bsu.famcs.rag.knowledge.model.TemporalIntent
import shuman.bsu.famcs.rag.knowledge.model.TemporalMode
import shuman.bsu.famcs.rag.llm.model.LlmRequest
import shuman.bsu.famcs.rag.llm.model.LlmRole
import shuman.bsu.famcs.rag.llm.service.LlmClient
import shuman.bsu.famcs.rag.platform.text.PromptLibrary
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Генерация ответа моделью с ролью GENERATOR.
 *
 * Разделы склеиваются через пустую строку и подставляются в системный промпт, исходный вопрос идёт последним сообщением.
 * Признак «не нашёл» берётся по фразе из промпта: при расхождении фразы в промпте и в конфиге приложение не запустится.
 * С [timeHints] под вопросом идёт строка о времени: сегодняшняя дата и правило о противоречиях для режима вопроса
 * (`prompts/answer-time-*.txt`), а подпись раздела называет тип страницы («хроника 2014 года», «новость от …», «основная
 * страница сайта»). Правило действует только в своём режиме: общее «верь новому» ломало вопросы с названным годом.
 *
 * @property llm клиент моделей.
 * @property prompts библиотека промптов.
 * @property noInfoMarker фраза, по которой ответ считается «не нашёл».
 */
class LlmAnswerGenerator(
    private val llm: LlmClient,
    private val prompts: PromptLibrary,
    /** Должна совпадать с фразой из `prompts/answer-system.txt`. Сравнение без учёта регистра и лишних пробелов. */
    private val noInfoMarker: String,
    /** Подписывать каждый раздел: «[Источник: название страницы, год]». */
    private val passageHeader: Boolean = false,
    /** Другие фразы отказа: ответ с любой из них тоже считается «не нашёл». */
    private val extraNoInfoMarkers: List<String> = emptyList(),
    /** Подсказки о времени в промпте; `null` — без них (часы нужны для сегодняшней даты). */
    private val timeHints: Clock? = null,
) : AnswerGenerator {
    init {
        // Если фразу в промпте поменяли, а в конфиге нет, «не нашёл» перестало бы распознаваться и под ним показывались бы источники.
        require(normalize(noInfoMarker) in normalize(prompts.render("answer-system"))) {
            "bot.rag.no-info-marker не найден в prompts/answer-system.txt: приведите фразы к одному виду"
        }
    }

    override suspend fun generate(
        question: String,
        context: DialogContext,
        passages: List<RetrievedPassage>,
        intent: TemporalIntent?,
    ): GeneratedAnswer {
        val system = prompts.render("answer-system", "context" to passages.joinToString("\n\n") { withHeader(it) })
        val human = prompts.render("answer-human", "input" to question) + timeLine(intent)?.let { "\n\n$it" }.orEmpty()
        val reply = llm.complete(LlmRequest(LlmRole.GENERATOR, context.toMessages(system, human)))
        return GeneratedAnswer(
            text = reply.text.trim(),
            noInfo = (listOf(noInfoMarker) + extraNoInfoMarkers).any { normalize(it) in normalize(reply.text) },
            provider = reply.provider,
            model = reply.model,
        )
    }

    /** Строка о времени под вопросом: дата и правило режима. `null`, если подсказки выключены или режим неизвестен. */
    private fun timeLine(intent: TemporalIntent?): String? {
        val clock = timeHints ?: return null
        val today = LocalDate.now(clock).format(DATE)
        return when (intent?.mode) {
            null -> null
            TemporalMode.CURRENT -> prompts.render("answer-time-current", "today" to today)
            TemporalMode.AS_OF -> prompts.render("answer-time-as-of", "today" to today, "years" to intent.years.sorted().joinToString(", "))
            TemporalMode.HISTORICAL -> prompts.render("answer-time-historical", "today" to today)
        }
    }

    /** Текст раздела для промпта; при включённой подписи впереди название страницы и год (с подсказками — и тип страницы). */
    private fun withHeader(passage: RetrievedPassage): String {
        if (!passageHeader) return passage.text
        val title = ChunkContext.shortTitle(passage.title)
        if (timeHints != null) return "[Источник: ${typedLabel(title, passage)}]\n${passage.text}"
        // Точная дата (оценка по странице) полезнее года: по ней модель выбирает более новое при противоречии.
        val dateText = passage.published?.format(DATE) ?: passage.year?.toString()
        val suffix = dateText?.let { ", $it" }.orEmpty()
        return "[Источник: $title$suffix]\n${passage.text}"
    }

    /**
     * Подпись раздела с типом страницы: хроника 2014 года — это не «новость 2014», а основная страница — самый надёжный источник
     * о нынешнем положении.
     */
    private fun typedLabel(
        title: String,
        passage: RetrievedPassage,
    ): String {
        val date = passage.published?.format(DATE)
        return when (passage.pageType) {
            PageType.HISTORY -> passage.year?.let { "Хроника $it года — события того года" } ?: "$title — хроника"
            PageType.NEWS -> date?.let { "$title, новость от $it" } ?: "$title, новость"
            PageType.EVENT -> listOfNotNull(title, passage.year?.toString()).joinToString(", ") + " — мероприятие"
            PageType.LIST -> "$title — перечень ссылок"
            PageType.SECTION, PageType.DEPARTMENT, PageType.CATALOG -> "$title — основная страница сайта"
        }
    }

    /** Приводит текст к виду для сравнения: нижний регистр, «ё» как «е», пробелы схлопнуты. */
    private fun normalize(text: String) = text
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("\\s+"), " ")
        .trim()

    private companion object {
        /** Формат даты в подписи раздела. */
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
