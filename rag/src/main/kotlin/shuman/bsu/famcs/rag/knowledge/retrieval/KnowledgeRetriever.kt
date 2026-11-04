package shuman.bsu.famcs.rag.knowledge.retrieval

import io.micrometer.core.instrument.MeterRegistry
import shuman.bsu.famcs.rag.knowledge.chunking.ChunkContext
import shuman.bsu.famcs.rag.knowledge.embedding.EmbeddingProvider
import shuman.bsu.famcs.rag.knowledge.glossary.Glossary
import shuman.bsu.famcs.rag.knowledge.model.HybridSearchRequest
import shuman.bsu.famcs.rag.knowledge.model.PageType
import shuman.bsu.famcs.rag.knowledge.model.RetrievalResult
import shuman.bsu.famcs.rag.knowledge.model.RetrievedCandidate
import shuman.bsu.famcs.rag.knowledge.model.RetrievedPassage
import shuman.bsu.famcs.rag.knowledge.model.SearchHit
import shuman.bsu.famcs.rag.knowledge.model.SparseVector
import shuman.bsu.famcs.rag.knowledge.model.TemporalIntent
import shuman.bsu.famcs.rag.knowledge.model.TemporalMode
import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import shuman.bsu.famcs.rag.knowledge.sparse.Bm25SparseEncoder
import shuman.bsu.famcs.rag.knowledge.store.KnowledgeBaseReader
import shuman.bsu.famcs.rag.platform.metrics.timed
import kotlin.time.TimeSource

/**
 * Поиск знаний по вопросу: от текста запроса до трёх лучших разделов.
 *
 * Порядок как в baseline: два вектора запроса (по смыслу и по словам) → гибридный поиск в Qdrant (десять фрагментов) →
 * замена фрагментов их родительскими разделами без повторов → реранкер оставляет лучшие [topN].
 * Реранкер оценивает именно родительские разделы, потому что именно их увидит модель.
 */
class KnowledgeRetriever(
    private val embeddings: EmbeddingProvider,
    private val sparse: Bm25SparseEncoder,
    private val reader: KnowledgeBaseReader,
    /** `null` — реранкер выключен: берутся первые [topN] разделов в порядке поиска. */
    private val reranker: Reranker?,
    private val topN: Int,
    private val meters: MeterRegistry,
    /** Поправка порядка по типу страницы и году вопроса; по умолчанию без поправок. */
    private val ranking: RankingPolicy = RankingPolicy.NEUTRAL,
    /** Подавать реранкеру название страницы и раздела вместе с текстом раздела. */
    private val rerankWithContext: Boolean = false,
    /** Кэш результатов по тексту запроса; `null` — без кэша. */
    private val cache: RetrievalCache? = null,
    /** Определитель временного намерения; `null` — годы из запроса без режима (прежнее поведение). */
    private val temporal: TemporalIntentDetector? = null,
    /** Типы страниц, без которых идёт третий поиск в вопросах «сейчас»; пусто — третьего поиска нет. */
    private val currentExcludedTypes: Set<PageType> = emptySet(),
    /** Словарь сокращений: раскрытие идёт вторым поиском по смыслу и в поиск по словам с весом [glossarySparseWeight]. */
    private val glossary: Glossary = Glossary.EMPTY,
    /** Вес слов полной формы в поиске по словам; исходные слова запроса весят 1. */
    private val glossarySparseWeight: Float = 0f,
) {
    /**
     * Ищет разделы базы знаний для запроса: гибридный поиск (смысл и слова) по фрагментам, переход к разделам-родителям
     * и переранжирование кросс-энкодером. Время каждого этапа пишется в метрику `retrieval.latency`.
     *
     * @param query самостоятельный запрос.
     * @param question вопрос пользователя до переформулировки (для временного намерения).
     * @param history текст истории диалога (годы, на которые мог сослаться переписчик).
     * @return лучшие разделы с оценками; пустой список, если ничего не нашлось.
     */
    suspend fun retrieve(
        query: String,
        question: String = query,
        history: String = "",
    ): RetrievalResult {
        val intent = temporal?.detect(question, query, history)
        // Режим входит в ключ: тот же запрос в другом диалоге может быть о другом годе.
        val key = "${intent?.mode}${intent?.years.orEmpty().sorted()}|$query"
        cache?.get(key)?.let {
            meters.counter("retrieval.cache", "outcome", "hit").increment()
            return it
        }
        val result = search(query, intent)
        cache?.let {
            meters.counter("retrieval.cache", "outcome", "miss").increment()
            it.put(key, result)
        }
        return result
    }

    /** Поиск без кэша: гибридный поиск, родители, реранкер, поправки порядка. */
    private suspend fun search(
        query: String,
        intent: TemporalIntent?,
    ): RetrievalResult {
        val searchStart = TimeSource.Monotonic.markNow()
        val excluded = if (intent?.mode == TemporalMode.CURRENT) currentExcludedTypes else emptySet()
        val expansion = glossary.expand(query)
        val hits = meters.timed("retrieval.latency", "stage", "search") {
            reader.search(
                HybridSearchRequest(
                    dense = embeddings.embedQuery(query),
                    sparse = withExpansion(sparse.encodeQuery(query), expansion?.addedText),
                    excludedTypes = excluded,
                    expandedDense = expansion?.let { embeddings.embedQuery(it.expandedQuery) },
                ),
            )
        }
        val searchMillis = searchStart.elapsedNow().inWholeMilliseconds
        val parents = uniqueParents(hits)
        if (parents.isEmpty()) return RetrievalResult(emptyList(), candidates = 0, searchMillis = searchMillis, intent = intent)

        if (reranker == null) {
            val selected = parents.take(topN)
            val pool = parents.map { it.toCandidate(relevance = null, selected = it in selected) }
            return RetrievalResult(selected.map { it.toPassage(relevance = null) }, parents.size, pool, searchMillis, intent = intent)
        }
        val rerankStart = TimeSource.Monotonic.markNow()
        val scores = meters.timed("retrieval.latency", "stage", "rerank") { reranker.score(query, parents.map { rerankText(it) }) }
        val rerankMillis = rerankStart.elapsedNow().inWholeMilliseconds
        val today = temporal?.today()
        val weights = if (intent == null || today == null) {
            val years = RankingPolicy.yearsIn(query)
            parents.associateWith { ranking.factor(it.pageType, it.year, years, it.orphan) }
        } else {
            parents.associateWith { ranking.factor(it.pageType, it.year, it.published, intent, today, it.orphan) }
        }
        // Порядок задаёт оценка реранкера с поправкой по типу страницы; в трассе остаётся и сама оценка, и множитель.
        val ranked = parents.zip(scores).sortedByDescending { (hit, score) -> score * weights.getValue(hit) }
        val selected = ranked.take(topN).map { it.first }.toSet()
        val pool = ranked.map { (hit, score) -> hit.toCandidate(score, selected = hit in selected, weight = weights.getValue(hit)) }
        return RetrievalResult(
            ranked.take(topN).map { (hit, score) ->
                hit.toPassage(score)
            },
            parents.size,
            pool,
            searchMillis,
            rerankMillis,
            intent,
        )
    }

    /**
     * Добавляет к вектору запроса слова полных форм с пониженным весом. Слова, которые уже есть в запросе, не дублируются:
     * исходный запрос остаётся главным (по исследованию завышенный вес расширения уводит поиск в сторону).
     */
    private fun withExpansion(
        base: SparseVector,
        added: String?,
    ): SparseVector {
        if (added.isNullOrBlank() || glossarySparseWeight <= 0f) return base
        val extra = sparse.encodeQuery(added)
        val known = base.indices.toSet()
        val fresh = extra.indices.indices.filter { extra.indices[it] !in known }
        return SparseVector(
            indices = base.indices + fresh.map { extra.indices[it] },
            values = base.values + FloatArray(fresh.size) { glossarySparseWeight },
        )
    }

    /** Кандидат для разбора поиска: раздел с оценкой, длиной и началом фрагмента, по которому он найден. */
    private fun SearchHit.toCandidate(
        relevance: Double?,
        selected: Boolean,
        weight: Double = 1.0,
    ) = RetrievedCandidate(
        parentId = parentId,
        url = url,
        title = title,
        relevance = relevance,
        parentChars = parentText.length,
        matchedFragment = text.take(MATCHED_PREVIEW),
        selected = selected,
        pageType = pageType,
        weight = weight,
    )

    /** Текст, который оценивает реранкер: раздел, а при включённой настройке с названием страницы и заголовком раздела впереди. */
    private fun rerankText(hit: SearchHit): String =
        if (rerankWithContext) "${ChunkContext.line(hit.title, hit.headings)}\n${hit.parentText}" else hit.parentText

    private companion object {
        /** Сколько знаков найденного фрагмента показывается в трассе. */
        const val MATCHED_PREVIEW = 160
        val WHITESPACE = Regex("\\s+")
    }

    /** Несколько фрагментов одного раздела дают один раздел. Порядок поиска сохраняется. */
    private fun uniqueParents(hits: List<SearchHit>): List<SearchHit> = hits
        .distinctBy { it.parentId.ifEmpty { it.id } }
        // Один и тот же текст на разных страницах (повторы разделов) занимал бы несколько мест в выдаче: остаётся первый.
        .distinctBy { it.parentText.replace(WHITESPACE, " ").trim() }

    /**
     * Переводит найденный фрагмент в раздел для промпта: берётся текст родителя, а не мелкого фрагмента.
     *
     * @param relevance оценка реранкера или `null`, если реранкер не применялся.
     */
    private fun SearchHit.toPassage(relevance: Double?) = RetrievedPassage(
        parentId = parentId,
        text = parentText,
        url = url,
        title = title,
        headings = headings,
        indexedAt = indexedAt,
        relevance = relevance,
        pageType = pageType,
        year = year,
        published = published,
    )
}
