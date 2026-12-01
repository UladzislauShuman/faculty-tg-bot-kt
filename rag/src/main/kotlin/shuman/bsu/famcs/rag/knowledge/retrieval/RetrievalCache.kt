package shuman.bsu.famcs.rag.knowledge.retrieval

import shuman.bsu.famcs.rag.knowledge.model.RetrievalResult
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Кэш результатов поиска по точному тексту запроса.
 *
 * Поиск — самая тяжёлая для процессора часть ответа (эмбеддинг запроса и реранкер на 20 разделах, около 4–5 с), а одинаковые
 * вопросы в боте повторяются («кто декан», «когда сессия»). Ответ модели не кэшируется: он зависит от истории диалога.
 * Результат поиска зависит только от запроса и индекса, поэтому кэш сбрасывается после каждой успешной индексации, а запись
 * живёт не дольше [ttl] (на случай ручной правки индекса и относительных дат вроде «в этом году»).
 * Потокобезопасен: все операции под одной блокировкой, записей немного.
 *
 * @property maxEntries сколько запросов хранится; при переполнении уходит давно не использованный.
 * @property ttl сколько живёт запись.
 */
class RetrievalCache(
    private val maxEntries: Int,
    private val ttl: Duration,
    private val clock: Clock,
) {
    private class Entry(
        val result: RetrievalResult,
        val storedAt: Instant,
    )

    // Порядок доступа (третий аргумент true): первым при переполнении уходит давно не использованный.
    private val entries = object : LinkedHashMap<String, Entry>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    /**
     * Сохранённый результат для запроса или `null`, если его нет или он устарел.
     *
     * @param query запрос поиска.
     */
    fun get(query: String): RetrievalResult? = synchronized(entries) {
        val key = keyOf(query)
        val entry = entries[key] ?: return null
        if (Duration.between(entry.storedAt, clock.instant()) > ttl) {
            entries.remove(key)
            return null
        }
        entry.result
    }

    /**
     * Сохраняет результат поиска для запроса.
     *
     * @param query запрос поиска.
     * @param result результат.
     */
    fun put(
        query: String,
        result: RetrievalResult,
    ) {
        synchronized(entries) { entries[keyOf(query)] = Entry(result, clock.instant()) }
    }

    /** Сбрасывает весь кэш: после индексации прежние результаты могут ссылаться на изменённые разделы. */
    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    /** Ключ: запрос без лишних пробелов. Регистр сохраняется: эмбеддинг и реранкер к нему чувствительны. */
    private fun keyOf(query: String) = query.trim().replace(WHITESPACE, " ")

    private companion object {
        const val INITIAL_CAPACITY = 64
        const val LOAD_FACTOR = 0.75f
        val WHITESPACE = Regex("\\s+")
    }
}
