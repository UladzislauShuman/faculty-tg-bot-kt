package shuman.bsu.famcs.rag.assistant.intent.handler

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.assistant.configuration.properties.RagHandlerProperties
import shuman.bsu.famcs.rag.assistant.dialog.model.DialogContext
import shuman.bsu.famcs.rag.assistant.intent.generator.AnswerGenerator
import shuman.bsu.famcs.rag.assistant.intent.generator.model.GeneratedAnswer
import shuman.bsu.famcs.rag.assistant.intent.handler.implementation.RagHandler
import shuman.bsu.famcs.rag.assistant.intent.model.HandlerInput
import shuman.bsu.famcs.rag.knowledge.model.HybridSearchRequest
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.SearchHit
import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import shuman.bsu.famcs.rag.knowledge.retrieval.KnowledgeRetriever
import shuman.bsu.famcs.rag.knowledge.sparse.Bm25SparseEncoder
import shuman.bsu.famcs.rag.knowledge.sparse.implementation.RussianTextAnalyzer
import shuman.bsu.famcs.rag.knowledge.store.KnowledgeBaseReader
import shuman.bsu.famcs.rag.platform.identifier.SessionId
import shuman.bsu.famcs.rag.testsupport.HashEmbeddingProvider
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Слабый поиск: при лучшей оценке ниже порога ответ по документам не генерируется, вопрос сразу считается «не нашёл». */
class RagHandlerWeakSearchTest {
    private val context = DialogContext(SessionId(1), summary = null, history = emptyList())
    private var generatorCalls = 0

    private fun hit(id: String) = SearchHit(
        id,
        0.5,
        "фрагмент $id",
        id,
        "текст раздела $id",
        "https://fpmi.bsu.by/$id",
        "Страница $id",
        emptyMap(),
        null,
        PageType.SECTION,
    )

    private fun handler(
        best: Double,
        threshold: Double,
    ): RagHandler {
        val hits = listOf(hit("a"), hit("b"))
        val reader = object : KnowledgeBaseReader {
            override suspend fun search(request: HybridSearchRequest) = hits

            override suspend fun chunkCount() = hits.size.toLong()
        }
        val reranker = object : Reranker {
            override suspend fun score(
                query: String,
                passages: List<String>,
            ) = listOf(best, best / 2)
        }
        val retriever = KnowledgeRetriever(
            embeddings = HashEmbeddingProvider(),
            sparse = Bm25SparseEncoder(RussianTextAnalyzer(40), 1.2, 0.75, 256.0),
            reader = reader,
            reranker = reranker,
            topN = 2,
            meters = SimpleMeterRegistry(),
        )
        val generator = AnswerGenerator { _, _, _, _ ->
            generatorCalls++
            GeneratedAnswer("ответ по документам", false, "p", "m")
        }
        val properties = RagHandlerProperties("нет точной информации", 3, weakSearchThreshold = threshold)
        return RagHandler(retriever, generator, properties, "нет", "модель недоступна", ZoneOffset.UTC)
    }

    private suspend fun RagHandler.ask() = handle(HandlerInput("Как написать письмо?", "Как написать письмо?", context))

    @Test
    fun `лучшая оценка ниже порога - не нашёл без вызова генератора`() = runTest {
        val output = handler(best = 0.1, threshold = 0.3).ask()

        assertTrue(output.noInfo)
        assertTrue(output.weakSearch)
        assertEquals("нет", output.text)
        assertEquals(0, generatorCalls)
    }

    @Test
    fun `оценка не ниже порога - обычный ответ по документам`() = runTest {
        val output = handler(best = 0.6, threshold = 0.3).ask()

        assertFalse(output.noInfo)
        assertFalse(output.weakSearch)
        assertEquals(1, generatorCalls)
    }

    @Test
    fun `нулевой порог выключает проверку`() = runTest {
        val output = handler(best = 0.01, threshold = 0.0).ask()

        assertFalse(output.weakSearch)
        assertEquals(1, generatorCalls)
    }
}
