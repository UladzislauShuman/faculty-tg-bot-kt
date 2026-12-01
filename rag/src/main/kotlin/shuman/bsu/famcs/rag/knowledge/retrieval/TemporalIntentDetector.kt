package shuman.bsu.famcs.rag.knowledge.retrieval

import io.github.oshai.kotlinlogging.KotlinLogging
import shuman.bsu.famcs.rag.knowledge.model.TemporalIntent
import shuman.bsu.famcs.rag.knowledge.model.TemporalMode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Определяет временное намерение вопроса правилами, без модели.
 *
 * Правила, а не LLM: детерминированы, проверяются юнит-тестами и не добавляют задержки; малая модель переписывания могла бы
 * по ошибке вставить год и переключить режим. Порядок проверки (`docs/Исследования/2026-10-26 Время и актуальность данных в RAG.md`, §3.2):
 * год (явный или относительный: «в прошлом году») → [TemporalMode.AS_OF]; исторические слова («был», «первый», «история»)
 * → [TemporalMode.HISTORICAL]; иначе [TemporalMode.CURRENT]. Год важнее исторических слов: «какой был балл в 2023» — о 2023 годе.
 * Сегодняшняя дата берётся из [clock]: тесты и замеры воспроизводимы.
 *
 * @property clock часы приложения.
 * @property zone часовой пояс бота (для относительных годов); по умолчанию пояс часов приложения.
 */
class TemporalIntentDetector(
    private val clock: Clock,
    private val zone: ZoneId = clock.zone,
) {
    /**
     * Намерение по исходному вопросу и его переформулировке.
     *
     * Годы переформулировки принимаются, только если они есть в вопросе или в истории диалога: переписчик подставляет год
     * из прошлого шага диалога («а сколько мест?» после «правила приёма 2024»), но не должен придумывать новый.
     *
     * @param question вопрос пользователя.
     * @param query самостоятельная формулировка для поиска.
     * @param history текст истории диалога (реплики и сводка); пусто без истории.
     */
    fun detect(
        question: String,
        query: String = question,
        history: String = "",
    ): TemporalIntent {
        val asked = of(question)
        if (query == question) return asked
        val rewritten = of(query)
        val known = yearsIn(question) + yearsIn(history)
        val invented = rewritten.years - known - asked.years
        if (invented.isNotEmpty()) {
            log.warn { "Переписчик добавил годы $invented, которых нет в вопросе и истории: режим по исходному вопросу" }
            return asked
        }
        return if (rewritten.mode == TemporalMode.AS_OF || asked.mode == TemporalMode.CURRENT) rewritten else asked
    }

    /** Сегодняшняя дата в часовом поясе бота: от неё считается возраст новостей. */
    fun today(): LocalDate = LocalDate.now(clock.withZone(zone))

    /**
     * Намерение одного текста.
     *
     * @param text вопрос или запрос.
     */
    fun of(text: String): TemporalIntent {
        val years = yearsIn(text)
        if (years.isNotEmpty()) return TemporalIntent(TemporalMode.AS_OF, years)
        val lower = text.lowercase()
        return if (HISTORICAL_MARKERS.any { it.containsMatchIn(lower) }) TemporalIntent.HISTORICAL else TemporalIntent.CURRENT
    }

    /** Явные годы и относительные («в этом году», «в прошлом году»), пересчитанные от сегодняшней даты. */
    private fun yearsIn(text: String): Set<Int> {
        if (text.isBlank()) return emptySet()
        val lower = text.lowercase()
        val today = today().year
        val relative = RELATIVE_YEARS.filter { (pattern, _) -> pattern.containsMatchIn(lower) }.map { (_, shift) -> today + shift }
        return YEAR.findAll(text).map { it.value.toInt() }.toSet() + relative
    }

    private companion object {
        /** Четыре цифры от 1960 до 2039, не часть длинного числа (телефона, номера приказа). */
        val YEAR = Regex("(?<!\\d)(19[6-9]\\d|20[0-3]\\d)(?!\\d)")

        /** Относительный год и сдвиг от текущего. «Позапрошлый» проверяется отдельно от «прошлого» (оба слова есть в одном). */
        val RELATIVE_YEARS = listOf(
            Regex("(?<![а-яё])(?:в|на) (?:этом|текущем|нынешнем) (?:учебном )?году") to 0,
            Regex("(?<![а-яё])(?:этого|текущего|нынешнего) (?:учебного )?года") to 0,
            Regex("(?<!поза)прошл(?:ом|ого) (?:учебном |учебного )?год") to -1,
            Regex("позапрошл(?:ом|ого) (?:учебном |учебного )?год") to -2,
            Regex("следующ(?:ем|его) (?:учебном |учебного )?год") to 1,
        )

        /**
         * Слова вопроса об истории. «Был» как отдельное слово, но не «были ли» («были ли изменения в расписании» — о нынешнем).
         * «Первый» — только рядом с должностью или событием («первый декан», «первый выпуск»): «первый курс», «первая сессия» — о нынешнем.
         */
        val HISTORICAL_MARKERS = listOf(
            Regex("(?<![а-яё])был(?:а|о|и)?(?![а-яё])(?! ли(?![а-яё]))"),
            Regex("бывш|прежн|предыдущ|(?<![а-яё])раньше(?![а-яё])|(?<![а-яё])ранее(?![а-яё])"),
            Regex("(?<![а-яё])перв(?:ый|ым|ая|ой|ого|ые|ыми|ом) (?:декан|заведующ|ректор|директор|выпуск|набор|председател)"),
            Regex("истори"),
            Regex("в каком году|с какого года|когда (?:был |была )?(?:основан|открыт|создан)|за вс[её] время"),
        )
    }
}
