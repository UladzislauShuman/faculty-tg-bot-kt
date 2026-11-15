package shuman.bsu.famcs.rag.assistant.intent.classifier.implementation

import shuman.bsu.famcs.rag.assistant.intent.classifier.SearchProbe
import shuman.bsu.famcs.rag.knowledge.retrieval.KnowledgeRetriever

/**
 * Проба поиском через обычный поиск бота: гибридный поиск, реранкер, поправки порядка.
 *
 * Результат попадает в кэш поиска, поэтому если вопрос вернётся в RAG, ветка RAG чаще всего возьмёт его из кэша, а не будет искать заново.
 * Компромисс (ADR-013): проба видит только самостоятельный запрос, без исходного вопроса и истории. В диалоге режим времени у пробы и у ветки RAG
 * может отличаться: тогда кэш промахивается (второй поиск) и проба решает по чуть другой выдаче. Доля промахов видна по метрике `retrieval.cache`.
 *
 * @property retriever поиск по базе знаний.
 * @property minRelevance наименьшая оценка реранкера лучшего раздела, при которой вопрос считается вопросом о факультете.
 */
class RetrievalSearchProbe(
    private val retriever: KnowledgeRetriever,
    private val minRelevance: Double,
) : SearchProbe {
    /** Без реранкера оценок нет: проба ничего не решает, вопрос остаётся в ветке модели. */
    override suspend fun found(query: String): Boolean = retriever.retrieve(query).bestRelevance?.let { it >= minRelevance } == true
}
