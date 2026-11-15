package shuman.bsu.famcs.rag.eval

import io.qdrant.client.QdrantClient
import io.qdrant.client.VectorFactory
import io.qdrant.client.VectorsFactory
import io.qdrant.client.WithPayloadSelectorFactory
import io.qdrant.client.WithVectorsSelectorFactory
import io.qdrant.client.grpc.Common.PointId
import io.qdrant.client.grpc.Points.PointStruct
import io.qdrant.client.grpc.Points.RetrievedPoint
import io.qdrant.client.grpc.Points.ScrollPoints
import io.qdrant.client.grpc.Points.UpsertPoints
import io.qdrant.client.grpc.Points.VectorOutput
import kotlinx.coroutines.guava.await
import shuman.bsu.famcs.rag.knowledge.chunking.ChunkContext
import shuman.bsu.famcs.rag.knowledge.configuration.properties.KnowledgeProperties
import shuman.bsu.famcs.rag.knowledge.model.SparseVector
import shuman.bsu.famcs.rag.knowledge.sparse.Bm25SparseEncoder
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantCollections
import shuman.bsu.famcs.rag.knowledge.store.implementation.QdrantPayload
import java.time.Clock

/**
 * Копирует рабочий индекс в новую коллекцию с другими словарными векторами BM25: смысловые векторы и данные точек переносятся как есть,
 * словарный вектор считается заново из того же текста, что при индексации (контекстная строка страницы и текст фрагмента).
 *
 * Зачем: смена анализатора, k, b или модификатора IDF меняет векторы документов, и проверка обычным путём требует полной переиндексации
 * (обход сайта ≈ 1 ч 16 мин). Копия строится за минуты и без сети.
 *
 * @property client клиент Qdrant.
 * @property properties настройки `bot.knowledge`: имена векторов, исходный алиас, размер пакета записи.
 */
class SparseIndexCopier(
    private val client: QdrantClient,
    private val properties: KnowledgeProperties,
) {
    private val qdrant = properties.qdrant

    /**
     * Строит коллекцию `<prefix>_<время>` из активной коллекции бота. Прежние коллекции с тем же префиксом удаляются.
     *
     * @param prefix префикс имени новой коллекции.
     * @param sparse настройки BM25 новой коллекции (модификатор IDF задаётся при создании).
     * @param encoder кодировщик BM25 с этими настройками.
     * @return имя новой коллекции и средняя длина фрагмента в термах анализатора.
     */
    suspend fun copy(
        prefix: String,
        sparse: KnowledgeProperties.Sparse,
        encoder: Bm25SparseEncoder,
    ): Copy {
        client
            .listCollectionsAsync(qdrant.requestTimeout)
            .await()
            .filter { it.startsWith("${prefix}_") }
            .forEach { client.deleteCollectionAsync(it, qdrant.requestTimeout).await() }
        val target = QdrantCollections(
            client,
            qdrant.copy(collectionAlias = prefix),
            sparse,
            properties.embedding.dimension,
            Clock.systemUTC(),
        ).create()

        val total = client.countAsync(qdrant.collectionAlias, null, true, qdrant.requestTimeout).await().toInt()
        val progress = EvalProgress("Копия индекса $target", total, every = 2000)
        var offset: PointId? = null
        var terms = 0L
        var copied = 0
        do {
            val request = ScrollPoints
                .newBuilder()
                .setCollectionName(qdrant.collectionAlias)
                .setLimit(qdrant.upsertBatchSize * 4)
                .setWithPayload(WithPayloadSelectorFactory.enable(true))
                .setWithVectors(WithVectorsSelectorFactory.enable(true))
                .apply { offset?.let(::setOffset) }
                .build()
            val page = client.scrollAsync(request, qdrant.requestTimeout).await()
            val points = page.resultList.map { point ->
                val text = searchText(point)
                val vector = encoder.encodeDocument(text)
                terms += vector.values.size
                progress.step()
                toPoint(point, vector)
            }
            for (batch in points.chunked(qdrant.upsertBatchSize)) {
                val upsert = UpsertPoints
                    .newBuilder()
                    .setCollectionName(target)
                    .setWait(true)
                    .addAllPoints(batch)
                    .build()
                client.upsertAsync(upsert, qdrant.requestTimeout).await()
            }
            copied += points.size
            offset = if (page.hasNextPageOffset()) page.nextPageOffset else null
        } while (offset != null)
        progress.finish("скопировано $copied точек")
        return Copy(target, copied, if (copied == 0) 0.0 else terms.toDouble() / copied)
    }

    /** Текст, из которого при индексации считались векторы фрагмента (см. `Indexer.toIndexed`). */
    private fun searchText(point: RetrievedPoint): String {
        val payload = point.payloadMap
        val text = payload[QdrantPayload.TEXT]?.stringValue.orEmpty()
        if (!properties.chunking.contextInSearchText) return text
        val headings = QdrantPayload.HEADING_KEYS
            .mapNotNull { name -> payload[QdrantPayload.headingKey(name)]?.stringValue?.let { name to it } }
            .toMap()
        return ChunkContext.searchText(payload[QdrantPayload.TITLE]?.stringValue.orEmpty(), headings, text)
    }

    /** Точка новой коллекции: тот же идентификатор, смысловой вектор и данные, новый словарный вектор. */
    private fun toPoint(
        point: RetrievedPoint,
        sparse: SparseVector,
    ): PointStruct {
        val dense = requireNotNull(point.vectors.vectors.vectorsMap[qdrant.denseVectorName]) {
            "У точки ${point.id} нет вектора ${qdrant.denseVectorName}"
        }
        return PointStruct
            .newBuilder()
            .setId(point.id)
            .setVectors(
                VectorsFactory.namedVectors(
                    mapOf(
                        qdrant.denseVectorName to VectorFactory.vector(denseValues(dense)),
                        qdrant.sparseVectorName to VectorFactory.vector(sparse.values.toList(), sparse.indices.toList()),
                    ),
                ),
            ).putAllPayload(point.payloadMap)
            .build()
    }

    /** Значения плотного вектора: новые версии Qdrant отдают их в поле `dense`, прежние — в `data`. */
    @Suppress("DEPRECATION")
    private fun denseValues(vector: VectorOutput): List<Float> = if (vector.hasDense()) vector.dense.dataList else vector.dataList

    /**
     * Итог копирования.
     *
     * @property collection имя новой коллекции.
     * @property points число точек.
     * @property meanTerms среднее число различных термов во фрагменте (ориентир для `average-length`: у коротких фрагментов почти равно длине).
     */
    data class Copy(
        val collection: String,
        val points: Int,
        val meanTerms: Double,
    )
}
