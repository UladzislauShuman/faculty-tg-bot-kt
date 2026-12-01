package shuman.bsu.famcs.rag.knowledge.glossary

import shuman.bsu.famcs.rag.knowledge.model.AbbreviationCandidate
import shuman.bsu.famcs.rag.knowledge.sparse.TextAnalyzer

/**
 * Собирает словарь сокращений по всему сайту из пар, найденных [AbbreviationExtractor] на отдельных страницах.
 *
 * Здесь основная точность (`docs/Исследования/2026-10-26 Словарь сокращений и расширение запроса.md`, §2.5): пары одного сокращения группируются по основам слов
 * полной формы (падежи склеиваются: «факультета …» и «факультет …» — одна группа); опора группы — число разных страниц.
 * Сокращение с двумя группами, каждая на двух страницах и больше, — многозначное: автоматически не раскрывается.
 * Сокращение почти на каждой странице помечается «везде»: в поиске по словам его полная форма бесполезна.
 * Итог проверяет человек: строки идут в `glossary.yaml` только после просмотра.
 *
 * @property analyzer анализатор поиска по словам (основы слов для склейки падежей).
 * @property everywhereShare с какой доли страниц сокращение считается «везде».
 */
class GlossaryBuilder(
    private val analyzer: TextAnalyzer,
    private val everywhereShare: Double = DEFAULT_EVERYWHERE_SHARE,
) {
    /**
     * Строка словаря для просмотра человеком.
     *
     * @property short сокращение.
     * @property full самая частая полная форма в группе.
     * @property pages на скольких страницах найдена пара.
     * @property patterns шаблоны, по которым найдена пара.
     * @property shortPages на скольких страницах встречается само сокращение.
     * @property everywhere сокращение почти на каждой странице.
     * @property ambiguous у сокращения несколько значений.
     * @property examples до трёх страниц-примеров.
     */
    data class Row(
        val short: String,
        val full: String,
        val pages: Int,
        val patterns: Set<String>,
        val shortPages: Int,
        val everywhere: Boolean,
        val ambiguous: Boolean,
        val examples: List<String>,
    )

    /**
     * Строит словарь.
     *
     * @param candidates пары со всех страниц.
     * @param shortPages на скольких страницах встречается каждое сокращение (для пометки «везде»).
     * @param totalPages всего страниц.
     */
    fun build(
        candidates: List<AbbreviationCandidate>,
        shortPages: Map<String, Int>,
        totalPages: Int,
    ): List<Row> = candidates
        .groupBy { it.short }
        .flatMap { (short, pairs) ->
            val groups = pairs.groupBy { analyzer.analyze(it.full).joinToString(" ") }.values
            val supported = groups.count { group -> group.distinctBy { it.url }.size >= 2 }
            groups.map { group ->
                val pages = group.distinctBy { it.url }
                val seen = shortPages[short] ?: pages.size
                Row(
                    short = short,
                    full = group
                        .groupingBy { it.full }
                        .eachCount()
                        .maxBy { it.value }
                        .key,
                    pages = pages.size,
                    patterns = group.map { it.pattern }.toSortedSet(),
                    shortPages = seen,
                    everywhere = totalPages > 0 && seen >= everywhereShare * totalPages,
                    ambiguous = supported >= 2,
                    examples = pages.take(MAX_EXAMPLES).map { it.url },
                )
            }
        }.sortedWith(compareByDescending<Row> { it.pages }.thenBy { it.short })

    private companion object {
        const val DEFAULT_EVERYWHERE_SHARE = 0.5
        const val MAX_EXAMPLES = 3
    }
}
