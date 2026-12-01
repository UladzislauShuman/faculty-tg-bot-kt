package shuman.bsu.famcs.rag.knowledge.store.implementation

import io.qdrant.client.ConditionFactory
import io.qdrant.client.QdrantClient
import io.qdrant.client.QueryFactory
import io.qdrant.client.WithPayloadSelectorFactory
import io.qdrant.client.grpc.Common.Filter
import io.qdrant.client.grpc.Points.Fusion
import io.qdrant.client.grpc.Points.PrefetchQuery
import io.qdrant.client.grpc.Points.ScoredPoint
import io.qdrant.client.grpc.Points.QueryPoints
import io.qdrant.client.grpc.Points.Rrf
import io.qdrant.client.grpc.Points.SearchParams
import kotlinx.coroutines.guava.await
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties.FusionMode
import shuman.bsu.famcs.rag.knowledge.model.HybridSearchRequest
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.SearchHit
import shuman.bsu.famcs.rag.knowledge.store.KnowledgeBaseReader
import shuman.bsu.famcs.rag.platform.runtime.RequestBatcher

/**
 * Гибридный поиск в Qdrant одним запросом.
 *
 * Поиски идут внутри Qdrant: по словам (sparse-вектор BM25) и от одного до трёх по смыслу (dense-вектор: запрос, запрос, раскрытый
 * словарём, и запрос без хроник и перечней в вопросах «сейчас»). Каждый возвращает свой список кандидатов, сервер сливает их по рангу (RRF). Результат читается вместе с родительским разделом: он лежит в данных
 * точки, второй запрос не нужен.
 */
class QdrantKnowledgeReader(
    private val client: QdrantClient,
    private val qdrant: KnowledgeProperties.Qdrant,
    private val search: KnowledgeProperties.Search,
    private val batcher: RequestBatcher<QueryPoints, List<ScoredPoint>>? = null,
) : KnowledgeBaseReader, AutoCloseable {
    override suspend fun search(request: HybridSearchRequest): List<SearchHit> {
        val searchParams = SearchParams
            .newBuilder()
            .setHnswEf(search.hnswEf.toLong())
            // Приближённый поиск по графу: на корпусе в тысячи фрагментов он неотличим от точного, но быстрее.
            .setExact(false)
            .build()

        val sparseLeg = PrefetchQuery
            .newBuilder()
            .setQuery(QueryFactory.nearest(request.sparse.values.toList(), request.sparse.indices.toList()))
            .setUsing(qdrant.sparseVectorName)
            .setLimit(search.candidatesPerLeg.toLong())
            .build()
        val denseLegs = buildList {
            add(denseLeg(request.dense, searchParams))
            // Раскрытый словарём запрос — отдельный поиск по смыслу.
            request.expandedDense?.let { add(denseLeg(it, searchParams)) }
            // Поиск по смыслу среди страниц других типов: в вопросах «сейчас» основная страница не должна
            // проигрывать место в кандидатах хроникам и перечням (docs/Исследования/2026-10-26 Время и актуальность данных в RAG.md, §3.3).
            if (request.excludedTypes.isNotEmpty()) add(denseLeg(request.dense, searchParams, excludingTypes(request.excludedTypes)))
        }

        val query = QueryPoints
            .newBuilder()
            .setCollectionName(qdrant.collectionAlias)
            .addPrefetch(sparseLeg)
            .apply {
                if (search.fusion == FusionMode.TWO_STAGE_RRF && denseLegs.size > 1) {
                    // Сначала поиски по смыслу сливаются между собой, затем их общий список — с поиском по словам в заданной пропорции.
                    // В одноступенчатом слиянии каждый поиск по смыслу получает свой вес, и при трёх таких поисках доля слов падает до ≈ 12%.
                    addPrefetch(
                        PrefetchQuery
                            .newBuilder()
                            .addAllPrefetch(denseLegs)
                            .setQuery(QueryFactory.fusion(Fusion.RRF))
                            .setLimit(search.candidatesPerLeg.toLong())
                            .build(),
                    )
                } else {
                    addAllPrefetch(denseLegs)
                }
            }.setQuery(fusionQuery(denseLegs.size))
            .setLimit(search.resultLimit.toLong())
            .setWithPayload(WithPayloadSelectorFactory.enable(true))
            .build()

        val points = batcher?.submit(query) ?: client.queryAsync(query, qdrant.requestTimeout).await()
        return points.map { point ->
            QdrantPayload.toHit(point.id.uuid, point.score.toDouble(), point.payloadMap)
        }
    }

    override fun close() {
        batcher?.close()
    }

    override suspend fun chunkCount(): Long {
        // До первой индексации алиаса нет. Это штатный случай: база пуста, а клиент Qdrant не должен писать ошибку в журнал.
        val aliasExists = client.listAliasesAsync(qdrant.requestTimeout).await().any { it.aliasName == qdrant.collectionAlias }
        return if (aliasExists) client.countAsync(qdrant.collectionAlias, null, true, qdrant.requestTimeout).await() else 0L
    }

    /**
     * Поиск по смыслу.
     *
     * @param vector вектор запроса.
     * @param params параметры поиска по графу.
     * @param filter ограничение по данным точек; `null` — без ограничения.
     */
    private fun denseLeg(
        vector: FloatArray,
        params: SearchParams,
        filter: Filter? = null,
    ): PrefetchQuery = PrefetchQuery
        .newBuilder()
        .setQuery(QueryFactory.nearest(vector.toList()))
        .setUsing(qdrant.denseVectorName)
        .setParams(params)
        .apply { filter?.let(::setFilter) }
        .setLimit(search.candidatesPerLeg.toLong())
        .build()

    /**
     * Итоговое слияние. RRF без весов повторяет baseline. RRF с весами: вес поиска по словам и вес каждого поиска по смыслу.
     * Двухступенчатое: поиски по смыслу уже слиты в один список, веса — у двух списков, слов и смысла.
     *
     * @param denseLegs сколько поисков по смыслу в запросе.
     */
    private fun fusionQuery(denseLegs: Int) = when (search.fusion) {
        FusionMode.RRF -> {
            QueryFactory.fusion(Fusion.RRF)
        }

        FusionMode.WEIGHTED_RRF, FusionMode.TWO_STAGE_RRF -> {
            val denseLists = if (search.fusion == FusionMode.TWO_STAGE_RRF) 1 else denseLegs
            QueryFactory.rrf(
                Rrf
                    .newBuilder()
                    .setK(search.rrfK)
                    // Порядок весов совпадает с порядком запросов в prefetch: сначала sparse, затем dense.
                    .addWeights(search.sparseWeight)
                    .apply { repeat(denseLists) { addWeights(search.denseWeight) } }
                    .build(),
            )
        }
    }

    /** Фильтр «тип страницы не из списка». */
    private fun excludingTypes(types: Set<PageType>): Filter = Filter
        .newBuilder()
        .apply { types.forEach { addMustNot(ConditionFactory.matchKeyword(QdrantPayload.PAGE_TYPE, it.name)) } }
        .build()
}
