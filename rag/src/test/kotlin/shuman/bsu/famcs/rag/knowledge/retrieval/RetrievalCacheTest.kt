package shuman.bsu.famcs.rag.knowledge.retrieval

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.knowledge.model.RetrievalResult
import shuman.bsu.famcs.rag.testsupport.MutableClock
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RetrievalCacheTest {
    private val clock = MutableClock()
    private val cache = RetrievalCache(maxEntries = 2, ttl = Duration.ofHours(1), clock = clock)

    private fun result(candidates: Int) = RetrievalResult(emptyList(), candidates = candidates, searchMillis = 1)

    @Test
    fun `повтор запроса берётся из кэша, лишние пробелы не мешают`() {
        val stored = result(5)
        cache.put("кто декан  ФПМИ", stored)

        assertSame(stored, cache.get(" кто декан ФПМИ "))
    }

    @Test
    fun `устаревшая запись не отдаётся`() {
        cache.put("кто декан", result(5))
        clock.advance(Duration.ofMinutes(61))

        assertNull(cache.get("кто декан"))
    }

    @Test
    fun `при переполнении уходит давно не использованный запрос`() {
        cache.put("первый", result(1))
        cache.put("второй", result(2))
        cache.get("первый")
        cache.put("третий", result(3))

        assertNull(cache.get("второй"))
        assertEquals(1, cache.get("первый")?.candidates)
    }

    @Test
    fun `после индексации кэш пуст`() {
        cache.put("кто декан", result(5))
        cache.clear()

        assertNull(cache.get("кто декан"))
    }
}
