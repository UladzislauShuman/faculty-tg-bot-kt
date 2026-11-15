package shuman.bsu.famcs.rag.eval

import shuman.bsu.famcs.rag.knowledge.rerank.Reranker
import java.util.concurrent.ConcurrentHashMap

/**
 * Реранкер с памятью оценок для сравнения многих вариантов поиска: варианты находят в основном одни и те же разделы,
 * и пара «вопрос — раздел» оценивается кросс-энкодером один раз (на процессоре это ≈ 0,5 с на раздел).
 *
 * @property delegate настоящий реранкер.
 */
class CachingReranker(
    private val delegate: Reranker,
) : Reranker {
    private val scores = ConcurrentHashMap<Pair<String, String>, Double>()

    /** Сколько пар оценено кросс-энкодером на самом деле. */
    val computed: Int get() = scores.size

    override suspend fun score(
        query: String,
        passages: List<String>,
    ): List<Double> {
        val missing = passages.distinct().filterNot { scores.containsKey(query to it) }
        if (missing.isNotEmpty()) {
            delegate.score(query, missing).forEachIndexed { i, score -> scores[query to missing[i]] = score }
        }
        return passages.map { scores.getValue(query to it) }
    }
}
