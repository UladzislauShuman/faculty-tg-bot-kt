package shuman.bsu.famcs.rag.assistant.intent.model

import shuman.bsu.famcs.rag.api.model.AnswerSource
import shuman.bsu.famcs.rag.knowledge.model.RetrievedCandidate
import shuman.bsu.famcs.rag.knowledge.model.RetrievedPassage

/** Что возвращает обработчик ветки. */
data class HandlerOutput(
    val text: String,
    /** Ответа в базе знаний нет. Такой ответ не показывает источников и считается в «пробелах знаний». */
    val noInfo: Boolean = false,
    val sources: List<AnswerSource> = emptyList(),
    /** Кто сформировал ответ. `null`, если модель не вызывалась. */
    val provider: String? = null,
    val model: String? = null,
    /** Разделы, которые увидела модель. Пусто у веток без поиска и когда поиск ничего не нашёл. Нужны для трассы ответа. */
    val passages: List<RetrievedPassage> = emptyList(),
    /** Кандидаты поиска до выбора реранкера. Нужны для трассы: видно, куда реранкер поставил нужный раздел. */
    val candidates: List<RetrievedCandidate> = emptyList(),
    /** Время поиска, реранкера и генерации ответа, мс. Нули у веток без поиска. */
    val searchMillis: Long = 0,
    val rerankMillis: Long = 0,
    val generationMillis: Long = 0,
    /** Близкие страницы для ответа «не нашёл»: пользователь может поискать сам. Пусто у обычных ответов. */
    val suggestions: List<AnswerSource> = emptyList(),
    /** Поиск слабый (лучшая оценка ниже `bot.rag.weak-search-threshold`): ответ по документам не генерировался. */
    val weakSearch: Boolean = false,
    /** Ветка, которая дала общий ответ после «не нашёл» (`bot.rag.no-info-fallback`); `null` — перехода не было. */
    val fallback: Intent? = null,
    /** Модель недоступна: вместо ответа отданы ссылки на найденные страницы. */
    val degraded: Boolean = false,
)
