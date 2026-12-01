package shuman.bsu.famcs.rag.assistant.intent.classifier

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.SemanticRouterStage
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentExamples
import shuman.bsu.famcs.rag.knowledge.embedding.EmbeddingProvider
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Роутер выбирает ветку только при достаточном сходстве и отрыве от других веток. */
class SemanticRouterStageTest {
    /** Эмбеддинги из таблицы: текст → вектор. Неизвестный текст — нулевой вектор. */
    private class TableEmbeddings(
        private val table: Map<String, FloatArray>,
    ) : EmbeddingProvider {
        var documentCalls = 0
        override val dimension = 2

        override suspend fun embedQuery(text: String) = table[text] ?: floatArrayOf(0f, 0f)

        override suspend fun embedDocuments(texts: List<String>): List<FloatArray> {
            documentCalls++
            return texts.map { embedQuery(it) }
        }
    }

    private val embeddings = TableEmbeddings(
        mapOf(
            "пример факультета" to floatArrayOf(1f, 0f),
            "пример общего" to floatArrayOf(0f, 1f),
            "кто декан" to floatArrayOf(0.95f, 0.05f),
            "непонятно" to floatArrayOf(0.7f, 0.7f),
        ),
    )
    private val examples = IntentExamples(mapOf(Intent.RAG to listOf("пример факультета"), Intent.GENERAL to listOf("пример общего")))
    private val router = SemanticRouterStage(embeddings, examples, minSimilarity = 0.8, minMargin = 0.1)

    @Test
    fun `близкий к примерам одной ветки запрос получает эту ветку`() = runTest {
        assertEquals(Intent.RAG, router.decide("кто декан"))
    }

    @Test
    fun `запрос посередине между ветками не решается`() = runTest {
        assertNull(router.decide("непонятно"))
    }

    @Test
    fun `векторы примеров считаются один раз`() = runTest {
        router.decide("кто декан")
        router.decide("непонятно")

        assertEquals(1, embeddings.documentCalls)
    }
}
