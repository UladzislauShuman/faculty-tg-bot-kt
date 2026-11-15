package shuman.bsu.famcs.rag.assistant.configuration.properties

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Тексты, которые бот отправляет без участия модели (`bot.messages`).
 *
 * Зачем в конфиге: формулировки правит автор без пересборки, а ответы на отказы не стоят токенов.
 * Метки `{имя}` подставляются в момент ответа. Тексты Telegram-команд лежат в настройках адаптера.
 */
@Validated
@ConfigurationProperties("bot.messages")
data class BotMessagesProperties(
    /** В базе знаний ничего не нашлось: модель не вызывается. */
    @field:NotBlank val noInfo: String,
    /** Добавляется к каждому ответу «не нашёл», чтобы человек мог продолжить поиск сам. */
    @field:NotBlank val noInfoHint: String,
    /** Начало общего ответа после «не нашёл» (`bot.rag.no-info-fallback: GENERAL`): человек видит, что дальше не данные факультета. */
    @field:NotBlank val noInfoGeneralPrefix: String = "В документах факультета я этого не нашёл. Общий ответ:",
    /** Ответ на вопросы о расписании: готовых данных нет, даётся ссылка. */
    @field:NotBlank val schedule: String,
    /** Превышен минутный лимит. Метка `{seconds}` — через сколько секунд можно повторить. */
    @field:NotBlank val rateLimitedMinute: String,
    /** Превышен суточный лимит. Метка `{limit}` — сколько вопросов в сутки доступно. */
    @field:NotBlank val rateLimitedDay: String,
    /** Предыдущий вопрос того же человека ещё обрабатывается. */
    @field:NotBlank val busy: String,
    /** Очередь полна или время ответа вышло. */
    @field:NotBlank val overloaded: String,
    /**
     * Вопрос встал в длинную очередь (`bot.limits.queue.delay-notice-from`): человеку сразу пишется, что ответ задержится.
     * Метка `{waiting}` — сколько вопросов ждут вместе с ним.
     */
    @field:NotBlank val queued: String =
        "Сейчас много вопросов: в очереди {waiting}. Ответ придёт с задержкой, я напишу, как только дойдёт очередь.",
    /** Языковая модель недоступна (провайдер упал или кончились деньги), а поиск тоже ничего не дал или вопрос не о документах. */
    @field:NotBlank val llmUnavailable: String =
        "Сейчас языковая модель недоступна, поэтому ответить не получится. Попробуйте позже или найдите ответ на сайте факультета: https://fpmi.bsu.by",
    /** Языковая модель недоступна, но поиск нашёл страницы: человек получает ссылки вместо ответа. */
    @field:NotBlank val llmUnavailableWithSources: String =
        "Сейчас не могу сформулировать ответ: языковая модель временно недоступна. Ответ, скорее всего, есть на страницах ниже. " +
            "Если не найдёте, обратитесь в деканат.",
    /** Исчерпан суточный бюджет системы. */
    @field:NotBlank val budgetExhausted: String,
    /** Внутренняя ошибка. */
    @field:NotBlank val error: String,
    /** Пользователь не дал согласия на обработку данных. */
    @field:NotBlank val consentRequired: String,
    /** Прислали не текст: фото, голос, файл. */
    @field:NotBlank val unsupportedInput: String,
    /** Слишком длинный вопрос. Метка `{limit}` — допустимая длина. */
    @field:NotBlank val tooLong: String,
    /** Бот на обслуживании. */
    @field:NotBlank val maintenance: String,
    /** Заголовок списка источников. */
    @field:NotBlank val sourcesTitle: String,
    /** Заголовок списка близких страниц под ответом «не нашёл»: пользователь может поискать сам. */
    @field:NotBlank val suggestionsTitle: String = "Возможно, поможет:",
    /** Пометка даты проверки у источника. Метка `{date}` — дата в формате ДД.ММ.ГГГГ. */
    @field:NotBlank val checkedOn: String,
    /** Предупреждение к ответам, где есть даты, сроки, суммы. */
    @field:NotBlank val dateCaveat: String,
)
