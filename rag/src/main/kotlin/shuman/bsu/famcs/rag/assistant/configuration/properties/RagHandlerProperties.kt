package shuman.bsu.famcs.rag.assistant.configuration.properties

import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import shuman.bsu.famcs.rag.assistant.pipeline.model.NoInfoFallback

/** Настройки ветки RAG (`bot.rag`). */
@Validated
@ConfigurationProperties("bot.rag")
data class RagHandlerProperties(
    /**
     * Фраза, по которой ответ модели считается «не нашёл». Должна совпадать с фразой из `prompts/answer-system.txt`:
     * при расхождении приложение не запустится. Сравнение без учёта регистра и лишних пробелов.
     */
    @field:NotBlank val noInfoMarker: String,
    /** Сколько источников показывать под ответом. */
    @field:Positive val maxSources: Int,
    /**
     * Подписывать каждый раздел в промпте: «[Источник: название страницы, год]». Модель видит, из какой страницы и какого года
     * текст, и при противоречии может выбрать более новый. Без подписи разделы склеены без указания источника.
     */
    val passageHeader: Boolean = false,
    /** Сколько близких страниц предлагать под ответом «не нашёл». 0 — не предлагать. */
    @field:Min(0) val maxSuggestions: Int = 0,
    /** Наименьшая оценка реранкера (с поправкой по типу страницы), при которой страница предлагается. Мусорные оценки около 0,01. */
    @field:DecimalMin("0.0") val suggestionMinScore: Double = 0.0,
    /**
     * Другие фразы отказа, которые тоже считаются «не нашёл». Модель иногда повторяет формулировку из истории диалога
     * («Не нашёл в документах факультета…»), и без этого под отказом показывались бы случайные источники. Проверка при запуске к ним не применяется.
     */
    val extraNoInfoMarkers: List<String> = emptyList(),
    /** Подсказки о времени в промпте ответа: сегодняшняя дата, правило режима вопроса, тип страницы в подписи раздела. */
    val timeHints: Boolean = false,
    /**
     * Слабый поиск: если лучший раздел набрал оценку реранкера ниже порога, ответ по документам не генерируется, вопрос
     * считается «не нашёл». Экономит вызов модели на вопросах, про которые в базе ничего нет. 0 — выключено.
     */
    @field:DecimalMin("0.0") @field:DecimalMax("1.0") val weakSearchThreshold: Double = 0.0,
    /** Что делать при «не нашёл»: только сказать об этом (`NONE`) или ещё дать общий ответ веткой GENERAL (`GENERAL`). */
    val noInfoFallback: NoInfoFallback = NoInfoFallback.NONE,
)
