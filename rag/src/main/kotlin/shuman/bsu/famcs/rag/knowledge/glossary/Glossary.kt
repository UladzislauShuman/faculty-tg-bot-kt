package shuman.bsu.famcs.rag.knowledge.glossary

import io.github.oshai.kotlinlogging.KotlinLogging
import org.yaml.snakeyaml.Yaml
import shuman.bsu.famcs.rag.knowledge.model.GlossaryEntry
import shuman.bsu.famcs.rag.knowledge.model.QueryExpansion

private val log = KotlinLogging.logger {}

/**
 * Словарь сокращений и раскрытие их в запросе (`docs/Исследования/2026-10-26 Словарь сокращений и расширение запроса.md`, §3).
 *
 * Сокращение узнаётся в запросе, если написано заглавными («ФПМИ», «ФПМИ-шный» не в счёт) или строчными («фпми»), когда оно
 * не короче трёх букв: двухбуквенные строчные («до», «то») — обычные слова. Многозначные не раскрываются.
 * Раскрытие не заменяет запрос, а дополняет: исходный поиск остаётся, полная форма идёт во второй поиск по смыслу и в поиск
 * по словам с пониженным весом (иначе расширение перевешивает исходные слова — дрейф запроса).
 */
class Glossary(
    entries: List<GlossaryEntry>,
) {
    private val byShort = entries.filterNot { it.ambiguous }.associateBy { normalize(it.short) }

    /** Пуст ли словарь. */
    val isEmpty: Boolean get() = byShort.isEmpty()

    /**
     * Раскрывает сокращения запроса.
     *
     * @param query запрос поиска.
     * @return раскрытие или `null`, если в запросе нет известных сокращений.
     */
    fun expand(query: String): QueryExpansion? {
        val applied = mutableListOf<GlossaryEntry>()
        val expanded = TOKEN.replace(query) { match ->
            val token = match.value
            val stem = CASE_TAIL.matchEntire(token)?.groupValues?.get(1) ?: token
            val entry = byShort[normalize(stem)]?.takeIf { recognizable(token, stem) && it !in applied }
            if (entry == null) {
                token
            } else {
                applied += entry
                "$token (${entry.full})"
            }
        }
        if (applied.isEmpty()) return null
        log.debug { "Раскрыты сокращения: ${applied.map { it.short }}" }
        return QueryExpansion(
            expandedQuery = expanded,
            addedText = applied.filterNot { it.everywhere }.joinToString(" ") { it.full },
            applied = applied.map { it.short },
        )
    }

    /** Заглавными — всегда; строчными — только от трёх букв. */
    private fun recognizable(
        token: String,
        stem: String,
    ) = stem.count { it.isUpperCase() } >= 2 || (token == token.lowercase() && stem.length >= MIN_LOWERCASE)

    private fun normalize(text: String) = text.lowercase().replace('ё', 'е')

    companion object {
        private val TOKEN = Regex("[A-Za-zА-Яа-яЁё][A-Za-zА-Яа-яЁё0-9]*")
        private val CASE_TAIL = Regex("([A-ZА-ЯЁ]{2,}[A-ZА-ЯЁ0-9]*)-?[а-яё]{1,3}")
        private const val MIN_LOWERCASE = 3

        /** Пустой словарь: раскрытий нет. */
        val EMPTY = Glossary(emptyList())

        /**
         * Читает словарь из YAML: список строк `short`, `full`, необязательные `everywhere` и `ambiguous`.
         *
         * @param yaml текст файла.
         */
        fun fromYaml(yaml: String): Glossary {
            val rows = Yaml().load<List<Map<String, Any?>>>(yaml).orEmpty()
            return Glossary(
                rows.map {
                    GlossaryEntry(
                        short = it.getValue("short").toString(),
                        full = it.getValue("full").toString(),
                        everywhere = it["everywhere"] == true,
                        ambiguous = it["ambiguous"] == true,
                    )
                },
            )
        }
    }
}
