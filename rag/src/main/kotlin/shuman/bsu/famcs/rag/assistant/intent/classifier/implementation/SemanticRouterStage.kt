package shuman.bsu.famcs.rag.assistant.intent.classifier.implementation

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentStage
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentExamples
import shuman.bsu.famcs.rag.knowledge.embedding.EmbeddingProvider
import kotlin.math.sqrt

/**
 * Второй шаг каскада: семантический роутер. Запрос сравнивается по смыслу с примерами каждой ветки; ветка выбирается,
 * только если ближайший пример достаточно похож и заметно ближе примеров других веток.
 *
 * Стоит один эмбеддинг запроса (≈ 0,1–0,2 с процессора), без токенов. Векторы примеров считаются один раз, при первом запросе.
 *
 * @property embeddings модель эмбеддингов (та же, что у поиска).
 * @property examples примеры веток.
 * @property minSimilarity наименьшее косинусное сходство с ближайшим примером.
 * @property minMargin на сколько ближайшая ветка должна обгонять следующую.
 */
class SemanticRouterStage(
    private val embeddings: EmbeddingProvider,
    private val examples: IntentExamples,
    private val minSimilarity: Double,
    private val minMargin: Double,
) : IntentStage {
    private val lock = Mutex()

    @Volatile
    private var vectors: List<Pair<Intent, FloatArray>>? = null

    override suspend fun decide(query: String): Intent? {
        val known = examplesVectors()
        if (known.isEmpty()) return null
        val vector = embeddings.embedQuery(query)
        // Лучшее сходство по каждой ветке: ветку представляет её ближайший пример.
        val best = known
            .groupBy({ it.first }, { cosine(vector, it.second) })
            .mapValues { (_, scores) -> scores.max() }
            .entries
            .sortedByDescending { it.value }
        val top = best.first()
        val runnerUp = best.getOrNull(1)?.value ?: 0.0
        return top.key.takeIf { top.value >= minSimilarity && top.value - runnerUp >= minMargin }
    }

    /** Векторы примеров: считаются один раз, при первом запросе, чтобы не замедлять запуск бота. */
    private suspend fun examplesVectors(): List<Pair<Intent, FloatArray>> = vectors ?: lock.withLock {
        vectors ?: examples.examples
            .flatMap { (intent, texts) -> texts.map { intent to it } }
            .let { pairs -> pairs.map { it.first }.zip(embeddings.embedDocuments(pairs.map { it.second })) }
            .also { vectors = it }
    }

    /** Косинусное сходство; не полагается на то, что векторы нормированы. */
    private fun cosine(
        a: FloatArray,
        b: FloatArray,
    ): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        return if (normA == 0.0 || normB == 0.0) 0.0 else dot / (sqrt(normA) * sqrt(normB))
    }
}
