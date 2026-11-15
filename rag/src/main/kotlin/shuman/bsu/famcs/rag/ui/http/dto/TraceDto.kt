package shuman.bsu.famcs.rag.ui.http.dto

import shuman.bsu.famcs.rag.api.model.AnswerTrace

/**
 * Трасса ответа в теле HTTP-ответа (параметр `trace=true`): ветка, запрос после переформулирования, найденные разделы, модель, токены.
 *
 * @property route выбранная ветка.
 * @property query запрос после переформулирования.
 * @property passages разделы, которые увидела модель, в порядке реранкера.
 * @property candidates кандидаты поиска в порядке реранкера, с отметкой «выбран».
 * @property searchMs время поиска, мс.
 * @property rerankMs время реранкера, мс.
 * @property generationMs время генерации ответа, мс.
 * @property provider провайдер, давший ответ (`null`, если модель не вызывалась).
 * @property model модель, давшая ответ.
 * @property tokensIn токены на вход за весь вопрос.
 * @property tokensOut токены на выход за весь вопрос.
 * @property calls вызовы моделей: роль, модель, промпт по сообщениям, ответ, токены.
 * @property fallback ветка общего ответа после «не нашёл» (`null` — перехода не было).
 * @property weakSearch поиск слабый, ответ по документам не генерировался.
 * @property degraded модель недоступна, вместо ответа отданы ссылки на найденные страницы.
 * @property queueMs ожидание места в очереди, мс.
 */
data class TraceDto(
    val route: String,
    val query: String,
    val passages: List<PassageDto>,
    val candidates: List<CandidateDto>,
    val searchMs: Long,
    val rerankMs: Long,
    val generationMs: Long,
    val provider: String?,
    val model: String?,
    val tokensIn: Int,
    val tokensOut: Int,
    val calls: List<CallDto>,
    val fallback: String?,
    val weakSearch: Boolean,
    val degraded: Boolean,
    val queueMs: Long,
) {
    /** Вызов модели: роль, модель, сообщения промпта, ответ, токены. */
    data class CallDto(
        val role: String,
        val model: String,
        val messages: List<MessageDto>,
        val reply: String,
        val tokensIn: Int,
        val tokensOut: Int,
    )

    /** Сообщение промпта: автор (`SYSTEM`, `USER`, `ASSISTANT`) и текст. */
    data class MessageDto(
        val author: String,
        val content: String,
    )

    /** Найденный раздел: адрес страницы, заголовок, оценка реранкера и текст, который ушёл в промпт. */
    data class PassageDto(
        val url: String,
        val title: String,
        val parentId: String,
        val relevance: Double?,
        val text: String,
    )

    /** Кандидат поиска: адрес, оценка реранкера, длина раздела, найденный фрагмент и признак «в промпте». */
    data class CandidateDto(
        val url: String,
        val title: String,
        val relevance: Double?,
        val chars: Int,
        val matchedFragment: String,
        val selected: Boolean,
        val pageType: String,
        val weight: Double,
    )

    companion object {
        /** Переводит трассу ядра в тело HTTP-ответа. */
        fun of(trace: AnswerTrace) = TraceDto(
            route = trace.route,
            query = trace.query,
            passages = trace.passages.map { PassageDto(it.url, it.title, it.parentId, it.relevance, it.text) },
            candidates = trace.candidates.map {
                CandidateDto(it.url, it.title, it.relevance, it.chars, it.matchedFragment, it.selected, it.pageType, it.weight)
            },
            searchMs = trace.searchMs,
            rerankMs = trace.rerankMs,
            generationMs = trace.generationMs,
            provider = trace.provider,
            model = trace.model,
            tokensIn = trace.tokensIn,
            tokensOut = trace.tokensOut,
            calls = trace.calls.map { call ->
                CallDto(call.role, call.model, call.messages.map { (a, c) -> MessageDto(a, c) }, call.reply, call.tokensIn, call.tokensOut)
            },
            fallback = trace.fallback,
            weakSearch = trace.weakSearch,
            degraded = trace.degraded,
            queueMs = trace.queueMs,
        )
    }
}
