package shuman.bsu.famcs.rag.knowledge.store

import io.qdrant.client.QdrantClient
import io.qdrant.client.QdrantGrpcClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.qdrant.QdrantContainer
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.model.HybridSearchRequest
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.SparseVector
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantCollections
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantKnowledgeReader
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantKnowledgeWriter
import shuman.bsu.famcs.rag.testsupport.MutableClock
import shuman.bsu.famcs.rag.testsupport.TestKnowledge
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Интеграционный тест хранилища знаний на настоящем Qdrant в контейнере (нужен Docker).
 * Проверяет схему коллекции, гибридный запрос, замену версии страницы и переключение алиаса.
 */
@Tag("integration")
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QdrantKnowledgeStoreIntegrationTest {
    companion object {
        @Container
        @JvmStatic
        val qdrantContainer = QdrantContainer("qdrant/qdrant:v1.17.1")
    }

    private lateinit var client: QdrantClient
    private val clock = MutableClock()

    @BeforeAll
    fun connect() {
        client = QdrantClient(QdrantGrpcClient.newBuilder(qdrantContainer.host, qdrantContainer.getMappedPort(6334), false).build())
    }

    @AfterAll
    fun disconnect() {
        client.close()
    }

    private fun newStore(
        alias: String,
        search: KnowledgeProperties.Search = TestKnowledge.search,
    ): Triple<QdrantCollections, QdrantKnowledgeWriter, QdrantKnowledgeReader> {
        val qdrant = TestKnowledge.qdrant(qdrantContainer.host, qdrantContainer.getMappedPort(6334), alias)
        val collections = QdrantCollections(client, qdrant, TestKnowledge.sparse, TestKnowledge.DIMENSION, clock)
        return Triple(
            collections,
            QdrantKnowledgeWriter(client, qdrant, collections),
            QdrantKnowledgeReader(client, qdrant, search),
        )
    }

    private val towardsX = floatArrayOf(1f, 0f, 0f, 0f)
    private val towardsY = floatArrayOf(0f, 1f, 0f, 0f)
    private val towardsZ = floatArrayOf(0f, 0f, 1f, 0f)

    @Test
    fun `поиск находит фрагмент по смыслу и отдаёт родителя, заголовки и источник`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_basic")
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/a",
                1,
                TestKnowledge.chunk("https://site/a", "про практику", towardsX, intArrayOf(10)),
                TestKnowledge.chunk("https://site/a", "про экзамены", towardsY, intArrayOf(20)),
            ),
        )

        val hits = reader.search(HybridSearchRequest(dense = towardsX, sparse = SparseVector(intArrayOf(999), floatArrayOf(1f))))

        val best = hits.first()
        assertEquals("про практику", best.text)
        assertEquals("Родительский раздел: про практику", best.parentText)
        assertEquals("https://site/a", best.url)
        assertEquals("Раздел", best.headings["H2"])
        assertNotNull(best.indexedAt)
    }

    @Test
    fun `тип и год страницы сохраняются в Qdrant и читаются при поиске`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_type")
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/history-1997",
                1,
                TestKnowledge.chunk("https://site/history-1997", "избран заведующий", towardsX, intArrayOf(10)),
                pageType = PageType.HISTORY,
                year = 1997,
            ),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/dean", 1, TestKnowledge.chunk("https://site/dean", "декан", towardsY, intArrayOf(20))),
        )

        val hits = reader.search(HybridSearchRequest(dense = towardsX, sparse = SparseVector(intArrayOf(999), floatArrayOf(1f))))

        val history = hits.first { it.url.endsWith("history-1997") }
        assertEquals(PageType.HISTORY, history.pageType)
        assertEquals(1997, history.year)
        val dean = hits.first { it.url.endsWith("dean") }
        assertEquals(PageType.SECTION, dean.pageType, "тип по умолчанию — основной раздел")
        assertEquals(null, dean.year)
    }

    @Test
    fun `дополнительные поиски по смыслу находят страницу, которой не хватило места в основном`() = runBlocking<Unit> {
        // По одному кандидату на поиск: основной поиск по смыслу берёт хронику, основная страница туда не помещается.
        val (collections, writer, reader) = newStore("kb_legs", TestKnowledge.search.copy(candidatesPerLeg = 1, resultLimit = 5))
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/history-2014",
                1,
                TestKnowledge.chunk("https://site/history-2014", "назначен деканом", towardsX, intArrayOf(10)),
                pageType = PageType.HISTORY,
                year = 2014,
            ),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/about",
                1,
                TestKnowledge.chunk("https://site/about", "декан", floatArrayOf(0.9f, 0.1f, 0f, 0f), intArrayOf(20)),
            ),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/nirs", 1, TestKnowledge.chunk("https://site/nirs", "НИРС", towardsZ, intArrayOf(30))),
        )
        val noWords = SparseVector(intArrayOf(999), floatArrayOf(1f))

        val plain = reader.search(HybridSearchRequest(dense = towardsX, sparse = noWords)).map { it.url }
        val current = reader.search(HybridSearchRequest(towardsX, noWords, excludedTypes = setOf(PageType.HISTORY))).map { it.url }
        val expanded = reader.search(HybridSearchRequest(towardsX, noWords, expandedDense = towardsZ)).map { it.url }

        assertEquals(listOf("https://site/history-2014"), plain)
        assertTrue("https://site/about" in current, "поиск без хроник нашёл основную страницу: $current")
        assertTrue("https://site/nirs" in expanded, "раскрытый запрос нашёл свою страницу: $expanded")
    }

    @Test
    fun `двухступенчатое слияние - поиски по смыслу сливаются между собой, затем с поиском по словам`() = runBlocking<Unit> {
        val search = TestKnowledge.search.copy(
            candidatesPerLeg = 2,
            resultLimit = 5,
            fusion = KnowledgeProperties.FusionMode.TWO_STAGE_RRF,
            denseWeight = 0.5f,
            sparseWeight = 0.5f,
        )
        val (collections, writer, reader) = newStore("kb_two_stage", search)
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/a", 1, TestKnowledge.chunk("https://site/a", "смысл", towardsX, intArrayOf(10))),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/z", 1, TestKnowledge.chunk("https://site/z", "другое", towardsZ, intArrayOf(20))),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/word",
                1,
                TestKnowledge.chunk("https://site/word", "Орлович", floatArrayOf(0f, 0f, 1f, 0f), intArrayOf(77)),
            ),
        )

        val found = reader
            .search(
                HybridSearchRequest(
                    dense = towardsX,
                    sparse = SparseVector(intArrayOf(77), floatArrayOf(1f)),
                    expandedDense = towardsZ,
                    excludedTypes = setOf(PageType.HISTORY),
                ),
            ).map { it.url }

        assertTrue("https://site/word" in found, "совпадение по слову не потерялось среди трёх поисков по смыслу: $found")
        assertTrue("https://site/a" in found, "совпадение по смыслу на месте: $found")
    }

    @Test
    fun `до первой индексации размер базы равен нулю без ошибки`() = runBlocking<Unit> {
        val (_, _, reader) = newStore("kb_never_created")

        assertEquals(0L, reader.chunkCount())
    }

    @Test
    fun `гибридный запрос объединяет совпадение по смыслу и совпадение по словам`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_hybrid")
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/h",
                1,
                TestKnowledge.chunk("https://site/h", "близок по смыслу", towardsX, intArrayOf(1)),
                TestKnowledge.chunk("https://site/h", "содержит нужное слово", towardsZ, intArrayOf(42)),
                TestKnowledge.chunk("https://site/h", "посторонний", towardsY, intArrayOf(7)),
            ),
        )

        val hits = reader.search(HybridSearchRequest(dense = towardsX, sparse = SparseVector(intArrayOf(42), floatArrayOf(1f))))

        val texts = hits.map { it.text }
        assertTrue(
            "близок по смыслу" in texts.take(2) && "содержит нужное слово" in texts.take(2),
            "оба сильных кандидата в начале: $texts",
        )
    }

    @Test
    fun `замена страницы удаляет фрагменты прежней версии, но не трогает другие страницы`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_replace")
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/p1", 1, TestKnowledge.chunk("https://site/p1", "старый текст", towardsX, intArrayOf(1))),
        )
        writer.replaceDocument(
            null,
            TestKnowledge.document(
                "https://site/p2",
                1,
                TestKnowledge.chunk("https://site/p2", "соседняя страница", towardsY, intArrayOf(2)),
            ),
        )

        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/p1", 2, TestKnowledge.chunk("https://site/p1", "новый текст", towardsX, intArrayOf(3))),
        )

        val texts = reader.search(HybridSearchRequest(towardsX, SparseVector(intArrayOf(3), floatArrayOf(1f)))).map { it.text }
        assertTrue("новый текст" in texts && "соседняя страница" in texts)
        assertTrue("старый текст" !in texts, "прежняя версия удалена: $texts")
        assertEquals(2, reader.chunkCount())
    }

    @Test
    fun `удаление страницы убирает её фрагменты`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_delete")
        collections.activate(collections.create())
        writer.replaceDocument(
            null,
            TestKnowledge.document("https://site/gone", 1, TestKnowledge.chunk("https://site/gone", "исчезнет", towardsX, intArrayOf(1))),
        )

        writer.deleteDocument(null, "https://site/gone")

        assertEquals(0, reader.chunkCount())
    }

    @Test
    fun `алиас атомарно переключается на новую коллекцию, а старые удаляются по лимиту`() = runBlocking<Unit> {
        val (collections, writer, reader) = newStore("kb_alias")
        val first = collections.create()
        collections.activate(first)
        writer.replaceDocument(
            first,
            TestKnowledge.document("https://site/v", 1, TestKnowledge.chunk("https://site/v", "версия один", towardsX, intArrayOf(1))),
        )

        clock.advance(Duration.ofSeconds(5))
        val second = collections.create()
        writer.replaceDocument(
            second,
            TestKnowledge.document("https://site/v", 1, TestKnowledge.chunk("https://site/v", "версия два", towardsX, intArrayOf(1))),
        )
        assertEquals(
            "версия один",
            reader.search(HybridSearchRequest(towardsX, SparseVector(intArrayOf(1), floatArrayOf(1f)))).first().text,
        )

        collections.activate(second)
        assertEquals(second, collections.active())
        assertEquals("версия два", reader.search(HybridSearchRequest(towardsX, SparseVector(intArrayOf(1), floatArrayOf(1f)))).first().text)

        clock.advance(Duration.ofSeconds(5))
        val third = collections.create()
        collections.activate(third)
        collections.dropOld()
        val remaining = client.listCollectionsAsync().get().filter { it.startsWith("kb_alias_") }
        assertEquals(setOf(third, second), remaining.toSet(), "остаются активная и одна прежняя (keepOldCollections = 1)")
    }
}
