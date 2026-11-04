package shuman.bsu.famcs.rag.knowledge.retrieval

import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.TemporalIntent
import shuman.bsu.famcs.rag.knowledge.model.TemporalMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.pow

/**
 * Поправка порядка выдачи после реранкера: множитель оценки по типу страницы, по времени вопроса и по «сиротству» страницы.
 *
 * Реранкер видит только текст раздела и не знает, что это перечень новостей или хроника. Поправка мягкая (множитель, а не фильтр):
 * по прочитанным исследованиям жёсткая отсечка по дате теряет полноту, а понижение нет.
 * Поправки по времени зависят от режима вопроса ([TemporalMode], `docs/Исследования/2026-10-26 Время и актуальность данных в RAG.md`, §3.3):
 * - «сейчас» ([TemporalMode.CURRENT]): хроника понижается сильнее ([currentHistoryWeight]), новости и мероприятия — по возрасту
 *   (полураспад [recencyHalfLifeDays], не ниже [recencyFloor]); страница без даты не понижается — нет даты не значит «старая»;
 * - «год Y» ([TemporalMode.AS_OF]): хроника года Y не понижается, страницы года Y повышаются ([yearBoost]), новизна не учитывается;
 * - «история» ([TemporalMode.HISTORICAL]): хроника не понижается, новизна не учитывается.
 * Новизна учитывается только в режиме «сейчас»: правило «верь более новому» для всех вопросов ломало вопросы с названным годом.
 *
 * @property typeWeights множители по типу страницы; не указанный тип — 1.
 * @property yearBoost множитель для страниц года из вопроса; 1 — без повышения.
 * @property orphanWeight множитель для страниц-«сирот» (найдены перебором номеров, на них нет ссылок); 1 — без понижения.
 * @property currentHistoryWeight множитель хроники в вопросах «сейчас»; `null` — как у типа в [typeWeights].
 * @property recencyHalfLifeDays за сколько дней вес новости в вопросах «сейчас» падает вдвое; 0 — без учёта возраста.
 * @property recencyFloor ниже какого множителя возраст новость не опускает.
 */
class RankingPolicy(
    private val typeWeights: Map<PageType, Double> = emptyMap(),
    private val yearBoost: Double = 1.0,
    private val orphanWeight: Double = 1.0,
    private val currentHistoryWeight: Double? = null,
    private val recencyHalfLifeDays: Int = 0,
    private val recencyFloor: Double = 1.0,
) {
    /**
     * Множитель для страницы при данном вопросе.
     *
     * @param type тип страницы.
     * @param pageYear год страницы или `null`.
     * @param published дата публикации (у новостей и мероприятий) или `null`.
     * @param intent временное намерение вопроса.
     * @param today сегодняшняя дата (для возраста новости).
     * @param orphan страница-«сирота».
     */
    fun factor(
        type: PageType,
        pageYear: Int?,
        published: LocalDate?,
        intent: TemporalIntent,
        today: LocalDate,
        orphan: Boolean = false,
    ): Double {
        val base = when {
            type != PageType.HISTORY -> typeWeights[type] ?: 1.0

            intent.mode == TemporalMode.CURRENT -> currentHistoryWeight ?: typeWeights[type] ?: 1.0

            // Хроника в вопросе о годе или об истории — то, о чём спрашивают.
            else -> 1.0
        }
        val yearMatches = intent.mode == TemporalMode.AS_OF && pageYear != null && pageYear in intent.years
        val dated = if (yearMatches) base * yearBoost else base
        val aged = if (intent.mode == TemporalMode.CURRENT && (type == PageType.NEWS || type == PageType.EVENT)) {
            dated * recency(published, today)
        } else {
            dated
        }
        return if (orphan) aged * orphanWeight else aged
    }

    /**
     * Прежняя форма вызова: годы из вопроса без режима. Есть годы — вопрос о годе, нет — о нынешнем положении.
     *
     * @param type тип страницы.
     * @param pageYear год страницы или `null`.
     * @param queryYears годы, названные в вопросе.
     * @param orphan страница-«сирота».
     */
    fun factor(
        type: PageType,
        pageYear: Int?,
        queryYears: Set<Int>,
        orphan: Boolean = false,
    ): Double {
        val intent = if (queryYears.isEmpty()) TemporalIntent.CURRENT else TemporalIntent(TemporalMode.AS_OF, queryYears)
        return factor(type, pageYear, null, intent, LocalDate.MIN, orphan)
    }

    /** Множитель возраста новости: `0,5^(возраст / полураспад)`, не ниже пола. Без даты или без полураспада — 1. */
    private fun recency(
        published: LocalDate?,
        today: LocalDate,
    ): Double {
        if (published == null || recencyHalfLifeDays <= 0) return 1.0
        val age = ChronoUnit.DAYS.between(published, today).coerceAtLeast(0)
        return maxOf(recencyFloor, HALF.pow(age.toDouble() / recencyHalfLifeDays))
    }

    companion object {
        /** Без поправок: порядок целиком по реранкеру (как было до введения типов страниц). */
        val NEUTRAL = RankingPolicy()

        private const val HALF = 0.5

        private val YEAR = Regex("(?<!\\d)(19[6-9]\\d|20[0-3]\\d)(?!\\d)")

        /** Годы, названные в вопросе (четыре цифры от 1960 до 2039). */
        fun yearsIn(query: String): Set<Int> = YEAR.findAll(query).map { it.value.toInt() }.toSet()
    }
}
