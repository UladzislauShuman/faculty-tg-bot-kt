package shuman.bsu.famcs.rag.knowledge.model

/**
 * Раскрытие сокращений в запросе.
 *
 * @property expandedQuery запрос, где после сокращения в скобках стоит полная форма: для второго поиска по смыслу.
 * @property addedText полные формы, которые добавляются в поиск по словам с пониженным весом (без сокращений «на каждой странице»).
 * @property applied какие сокращения раскрыты (для журнала).
 */
data class QueryExpansion(
    val expandedQuery: String,
    val addedText: String,
    val applied: List<String>,
)
