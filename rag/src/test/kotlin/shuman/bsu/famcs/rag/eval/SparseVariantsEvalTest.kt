package shuman.bsu.famcs.rag.eval

import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import shuman.bsu.famcs.rag.eval.model.EvalCase
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties.AnalyzerType
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties.FusionMode
import shuman.bsu.famcs.rag.knowledge.model.HybridSearchRequest
import shuman.bsu.famcs.rag.knowledge.retrieval.KnowledgeRetriever
import shuman.bsu.famcs.rag.knowledge.sparse.Bm25SparseEncoder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToInt

/**
 * Сравнение настроек поиска по словам (BM25) и слияния с поиском по смыслу, без переиндексации сайта и без языковых моделей.
 *
 * Для каждого варианта документов (анализатор, модификатор IDF, средняя длина) рабочий индекс копируется в отдельную коллекцию
 * с пересчитанными словарными векторами ([SparseIndexCopier]); варианты слияния (RRF и RRF с весами) проверяются на лучшей копии.
 * Поиск идёт как в приложении: время вопроса, словарь сокращений, реранкер, те же поправки порядка.
 *
 * Меры: нужная страница среди кандидатов гибридного поиска до реранкера (recall@20 — именно на это влияет BM25),
 * место страницы после реранкера (hit@1, hit@3, hit@N — попала в промпт, MRR), доля слов эталона в разделах промпта.
 * Страница из `url` набора — заниженная мера (docs/Планы и идеи/Технический долг.md №1), но одинаковая для всех вариантов.
 *
 * Лучшая копия остаётся в Qdrant (имя в отчёте): на неё можно переключить алиас и прогнать полный набор в студии с теми же настройками.
 * Отчёт: `build/reports/eval/sparse_variants.md`. Запуск: `./gradlew evalTest --tests '*SparseVariantsEvalTest'`.
 * Нужны: Qdrant бота с индексом на адресе из `application.yaml` и файлы моделей в `models/`.
 */
@Tag("eval")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SparseVariantsEvalTest {
    private lateinit var stack: EvalStack
    private lateinit var reranker: CachingReranker

    /** Вариант словарных векторов документов: строится своя копия индекса. */
    private data class DocVariant(
        val name: String,
        val sparse: KnowledgeProperties.Sparse,
    )

    /** Итоги варианта. */
    private data class Score(
        val name: String,
        val collection: String,
        val recall: Double,
        val hit1: Double,
        val hit3: Double,
        val hitN: Double,
        val mrr: Double,
        val coverage: Double,
    )

    @BeforeAll
    fun start() {
        stack = EvalStack()
        reranker =
            CachingReranker(requireNotNull(stack.reranker) { "Реранкер выключен в настройках: сравнение без него не похоже на бота" })
    }

    @AfterAll
    fun stop() = stack.close()

    @Test
    fun `варианты BM25 и слияния на копиях индекса`() = runBlocking {
        val cases = QaSetLoader
            .load(Path.of(System.getProperty("eval.qaSet", "eval/qa-set.yaml")))
            .filter { it.standalone && it.expectedUrl.isNotBlank() }
        val base = stack.properties.sparse
        val copier = SparseIndexCopier(stack.client, stack.properties)

        val russianIdf = base.copy(analyzer = AnalyzerType.RUSSIAN, idfModifier = true)
        val docVariants = mutableListOf(
            DocVariant("сейчас: ${base.analyzer}, IDF ${onOff(base.idfModifier)}", base),
            DocVariant("FASTEMBED + IDF", base.copy(analyzer = AnalyzerType.FASTEMBED_COMPATIBLE, idfModifier = true)),
            DocVariant("русский стеммер", base.copy(analyzer = AnalyzerType.RUSSIAN, idfModifier = false)),
            DocVariant("русский + IDF", russianIdf),
        )
        val scores = mutableListOf<Score>()
        var russianMeanTerms = 0.0
        for ((index, variant) in docVariants.withIndex()) {
            println("Варианты BM25: ${index + 1} из ${docVariants.size + EXTRA_VARIANTS} — ${variant.name}")
            val encoder = stack.sparseEncoder(variant.sparse)
            val copy = copier.copy("$PREFIX$index", variant.sparse, encoder)
            if (variant.sparse == russianIdf) russianMeanTerms = copy.meanTerms
            scores += score(variant.name, copy.collection, encoder, stack.properties.search, cases)
        }

        // Средняя длина у FastEmbed — константа 256, а фрагменты втрое-вчетверо короче: поправка на длину почти не работает.
        val meanLength = russianMeanTerms.roundToInt().coerceAtLeast(1).toDouble()
        val lengthVariant = DocVariant("русский + IDF, средняя длина $meanLength (по корпусу)", russianIdf.copy(averageLength = meanLength))
        println("Варианты BM25: ${docVariants.size + 1} из ${docVariants.size + EXTRA_VARIANTS} — ${lengthVariant.name}")
        val lengthEncoder = stack.sparseEncoder(lengthVariant.sparse)
        val lengthCopy = copier.copy("$PREFIX${docVariants.size}", lengthVariant.sparse, lengthEncoder)
        scores += score(lengthVariant.name, lengthCopy.collection, lengthEncoder, stack.properties.search, cases)
        docVariants += lengthVariant

        // Слияние проверяется на лучшей копии: веса меняют только порядок кандидатов, переиндексация не нужна.
        val bestIndex = scores.indices.maxWith(compareBy({ scores[it].hit3 }, { scores[it].mrr }))
        val best = scores[bestIndex]
        val bestEncoder = stack.sparseEncoder(docVariants[bestIndex].sparse)
        // RRF с весами даёт вес каждому поиску по смыслу; двухступенчатое — сначала сливает их между собой (доля слов не размывается).
        val fusions = listOf(
            Triple(FusionMode.WEIGHTED_RRF, 0.7f, 0.3f),
            Triple(FusionMode.WEIGHTED_RRF, 0.5f, 0.5f),
            Triple(FusionMode.WEIGHTED_RRF, 0.3f, 0.7f),
            Triple(FusionMode.TWO_STAGE_RRF, 0.7f, 0.3f),
            Triple(FusionMode.TWO_STAGE_RRF, 0.5f, 0.5f),
        )
        fusions.forEachIndexed { i, (mode, dense, sparse) ->
            val kind = if (mode == FusionMode.TWO_STAGE_RRF) "двухступенчатое RRF" else "RRF с весами"
            val name = "${best.name}; $kind: смысл $dense, слова $sparse"
            println("Варианты BM25: ${docVariants.size + i + 1} из ${docVariants.size + EXTRA_VARIANTS} — $name")
            val search = stack.properties.search.copy(fusion = mode, denseWeight = dense, sparseWeight = sparse)
            scores += score(name, best.collection, bestEncoder, search, cases)
        }

        // Остаётся только лучшая копия: остальные занимают память Qdrant.
        val winner = scores.maxWith(compareBy({ it.hit3 }, { it.mrr })).collection
        scores.map { it.collection }.distinct().filter { it != winner }.forEach {
            stack.client.deleteCollectionAsync(it, stack.properties.qdrant.requestTimeout).await()
        }

        val report = Path.of("build/reports/eval/sparse_variants.md")
        Files.createDirectories(report.parent)
        val text = render(scores, cases.size, winner)
        Files.writeString(report, text)
        println(text)
        assertTrue(scores.isNotEmpty())
    }

    /** Прогоняет вопросы через вариант: кандидаты гибридного поиска и поиск целиком, как в приложении. */
    private suspend fun score(
        name: String,
        collection: String,
        encoder: Bm25SparseEncoder,
        search: KnowledgeProperties.Search,
        cases: List<EvalCase>,
    ): Score {
        val reader = stack.reader(collection, search)
        val retriever: KnowledgeRetriever = stack.retriever(
            ranking = stack.temporalRanking(),
            temporal = stack.properties.ranking.temporalEnabled,
            withGlossary = stack.properties.glossary.enabled,
            sparse = encoder,
            reader = reader,
            reranker = reranker,
        )
        var recall = 0
        var hit1 = 0
        var hit3 = 0
        var hitN = 0
        var mrr = 0.0
        var coverage = 0.0
        val progress = EvalProgress("Вариант «$name»", cases.size, every = 25)
        for (case in cases) {
            progress.step()
            val candidates = reader.search(
                HybridSearchRequest(dense = stack.embeddings.embedQuery(case.question), sparse = encoder.encodeQuery(case.question)),
            )
            if (candidates.any { it.url == case.expectedUrl }) recall++
            val found = retriever.retrieve(case.question).passages
            val rank = found.indexOfFirst { it.url == case.expectedUrl } + 1
            if (rank == 1) hit1++
            if (rank in 1..3) hit3++
            if (rank > 0) {
                hitN++
                mrr += 1.0 / rank
            }
            coverage += AnswerCoverage.share(case.referenceAnswer, found.joinToString("\n") { it.text })
        }
        progress.finish("оценок реранкера всего: ${reranker.computed}")
        val n = cases.size.toDouble()
        return Score(name, collection, recall / n, hit1 / n, hit3 / n, hitN / n, mrr / n, coverage / n)
    }

    /** Таблица вариантов. */
    private fun render(
        scores: List<Score>,
        n: Int,
        winner: String,
    ): String = buildString {
        fun pct(x: Double) = "%.0f%%".format(100 * x)
        appendLine("# Поиск по словам (BM25) и слияние: варианты на копиях индекса ($n одиночных вопросов)")
        appendLine()
        appendLine("Лучшая копия оставлена в Qdrant: `$winner`. Остальные удалены.")
        appendLine()
        appendLine(
            "| Вариант | страница среди кандидатов (recall@20) | hit@1 | hit@3 | в промпте (hit@${stack.topN}) | MRR | слова эталона в промпте |",
        )
        appendLine("|---|---|---|---|---|---|---|")
        for (s in scores) {
            appendLine(
                "| ${s.name} | ${pct(
                    s.recall,
                )} | ${pct(s.hit1)} | ${pct(s.hit3)} | ${pct(s.hitN)} | ${"%.3f".format(s.mrr)} | ${pct(s.coverage)} |",
            )
        }
    }

    private fun onOff(value: Boolean) = if (value) "вкл" else "выкл"

    private companion object {
        /** Префикс копий: не совпадает с алиасом бота, поэтому уборка старых коллекций бота их не трогает. */
        const val PREFIX = "sparse_eval_"

        /** Варианты сверх списка документов: средняя длина по корпусу и пять вариантов слияния. */
        const val EXTRA_VARIANTS = 6
    }
}
