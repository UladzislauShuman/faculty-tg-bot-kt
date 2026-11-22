package shuman.bsu.famcs.rag.eval

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.qdrant.client.QdrantClient
import kotlinx.coroutines.Dispatchers
import shuman.bsu.famcs.rag.knowledge.configuration.KnowledgeConfiguration
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.embedding.EmbeddingProvider
import shuman.bsu.famcs.rag.knowledge.glossary.Glossary
import shuman.bsu.famcs.rag.knowledge.onnx.OnnxSession
import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import shuman.bsu.famcs.rag.knowledge.retrieval.KnowledgeRetriever
import shuman.bsu.famcs.rag.knowledge.retrieval.RankingPolicy
import shuman.bsu.famcs.rag.knowledge.retrieval.TemporalIntentDetector
import shuman.bsu.famcs.rag.knowledge.sparse.Bm25SparseEncoder
import shuman.bsu.famcs.rag.knowledge.store.KnowledgeBaseReader
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantKnowledgeReader
import shuman.bsu.famcs.rag.platform.runtime.AppDispatchers
import java.time.Clock

/**
 * Настоящий стек поиска для проверок качества: те же модели ONNX, тот же Qdrant и те же настройки из `application.yaml`,
 * что и у бота, но без Spring, Postgres и языковых моделей.
 *
 * Бины собираются теми же методами [KnowledgeConfiguration], поэтому проверка идёт по настоящей сборке, а не по копии.
 * Нужны запущенный Qdrant на адресе из настроек (с проиндексированной базой) и файлы моделей в `models/`.
 */
class EvalStack : AutoCloseable {
    /** Настройки раздела `bot.knowledge` из `application.yaml`. */
    val properties: KnowledgeProperties = EvalConfig.knowledge()
    private val config = KnowledgeConfiguration()
    private val dispatchers = AppDispatchers(cpu = Dispatchers.Default, database = Dispatchers.IO)

    private val embeddingSession: OnnxSession = config.embeddingModel(properties)
    private val rerankerSession: OnnxSession? = if (properties.reranker.enabled) config.rerankerModel(properties) else null

    /** Клиент Qdrant: для проверок, которые сами строят коллекции (варианты BM25). */
    val client: QdrantClient = config.qdrantClient(properties)

    /** Смысловые векторы запросов. */
    val embeddings: EmbeddingProvider = config.embeddingProvider(embeddingSession, properties, dispatchers)

    /** Кодировщик BM25. */
    val sparse: Bm25SparseEncoder = config.sparseEncoder(config.textAnalyzer(properties), properties)

    /** Чтение из активной коллекции Qdrant. */
    val reader: KnowledgeBaseReader = reader(properties.qdrant.collectionAlias)

    /** Реранкер (кросс-энкодер); `null`, если выключен в настройках. */
    val reranker: Reranker? = rerankerSession?.let { config.reranker(it, properties, dispatchers) }

    /** Сколько разделов оставляет реранкер (`bot.knowledge.reranker.top-n`). */
    val topN: Int = properties.reranker.topN

    /**
     * Кодировщик BM25 с другими настройками (анализатор, k, b, средняя длина), собранный тем же методом, что и в приложении.
     *
     * @param sparse настройки поиска по словам.
     */
    fun sparseEncoder(sparse: KnowledgeProperties.Sparse): Bm25SparseEncoder =
        properties.copy(sparse = sparse).let { config.sparseEncoder(config.textAnalyzer(it), it) }

    /**
     * Чтение из заданной коллекции с заданными настройками слияния (RRF или RRF с весами).
     *
     * @param collection имя коллекции или алиаса Qdrant.
     * @param search настройки поиска.
     */
    fun reader(
        collection: String,
        search: KnowledgeProperties.Search = properties.search,
    ): KnowledgeBaseReader =
        QdrantKnowledgeReader(client, properties.qdrant.copy(collectionAlias = collection), search)

    /**
     * Поиск целиком: гибридный поиск, родители, реранкер. Поправки порядка и подача контекста реранкеру берутся из настроек,
     * но их можно заменить, чтобы сравнить варианты на одном индексе.
     *
     * @param ranking поправка порядка по типу страницы и году.
     * @param rerankWithContext подавать реранкеру название страницы и раздел.
     * @param temporal учитывать время вопроса (режим, третий поиск в вопросах «сейчас»), как в приложении.
     * @param withGlossary раскрывать сокращения словарём `glossary.yaml`.
     * @param sparse кодировщик BM25 запроса; должен совпадать с тем, которым строилась коллекция [reader].
     * @param reader откуда искать.
     * @param reranker реранкер (например, с кэшем оценок для сравнения многих вариантов).
     */
    fun retriever(
        ranking: RankingPolicy =
            RankingPolicy(properties.ranking.typeWeights, properties.ranking.yearBoost, properties.ranking.orphanWeight),
        rerankWithContext: Boolean = properties.ranking.rerankWithContext,
        topN: Int = this.topN,
        temporal: Boolean = false,
        withGlossary: Boolean = false,
        sparse: Bm25SparseEncoder = this.sparse,
        reader: KnowledgeBaseReader = this.reader,
        reranker: Reranker? = this.reranker,
    ) = KnowledgeRetriever(
        embeddings = embeddings,
        sparse = sparse,
        reader = reader,
        reranker = reranker,
        topN = topN,
        meters = SimpleMeterRegistry(),
        ranking = ranking,
        rerankWithContext = rerankWithContext,
        temporal = if (temporal) TemporalIntentDetector(Clock.systemDefaultZone()) else null,
        currentExcludedTypes = if (temporal) properties.ranking.currentExcludedTypes else emptySet(),
        glossary = if (withGlossary) glossary else Glossary.EMPTY,
        glossarySparseWeight = properties.glossary.sparseWeight,
    )

    /** Поправка порядка как в приложении: с учётом времени вопроса. */
    fun temporalRanking(orphanWeight: Double = properties.ranking.orphanWeight) = properties.ranking.let {
        RankingPolicy(it.typeWeights, it.yearBoost, orphanWeight, it.currentHistoryWeight, it.recencyHalfLifeDays, it.recencyFloor)
    }

    /** Словарь сокращений из `src/main/resources/glossary.yaml`. */
    val glossary: Glossary by lazy {
        Glossary.fromYaml(requireNotNull(javaClass.getResourceAsStream("/glossary.yaml")).use { it.readBytes().toString(Charsets.UTF_8) })
    }

    /** Поиск с настройками из `application.yaml`. */
    val retriever = retriever()

    override fun close() {
        client.close()
        rerankerSession?.close()
        embeddingSession.close()
    }
}
