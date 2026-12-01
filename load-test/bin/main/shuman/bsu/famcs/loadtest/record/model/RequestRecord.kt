package shuman.bsu.famcs.loadtest.record.model

import shuman.bsu.famcs.loadtest.question.model.QuestionKind

/**
 * Итог одного запроса к боту. Текст вопроса не пишется: он есть в наборе, а в данных прогона нужен только номер пользователя.
 *
 * @property sentAtMs когда запрос ушёл, мс Unix.
 * @property userId Telegram ID виртуального пользователя.
 * @property kind первый раз, популярный повтор, второй круг или шаг диалога.
 * @property step номер шага диалога (с 1); у одиночного вопроса 1.
 * @property httpStatus код HTTP; `null` — ответа не было (обрыв, таймаут клиента).
 * @property botStatus статус бота (`ANSWERED`, `NO_INFO`, `OVERLOADED` …); `null` — тело не разобрано.
 * @property latencyMs время ответа глазами клиента, мс.
 * @property botElapsedMs время ответа по часам бота, мс.
 * @property queueMs ожидание места в очереди, мс (из трассы).
 * @property searchMs время гибридного поиска, мс (из трассы).
 * @property rerankMs время реранкера, мс (из трассы).
 * @property generationMs время генерации ответа, мс (из трассы).
 * @property route ветка бота.
 * @property tokensIn токены на вход за вопрос.
 * @property tokensOut токены на выход за вопрос.
 */
data class RequestRecord(
    val sentAtMs: Long,
    val userId: Long,
    val kind: QuestionKind,
    val step: Int,
    val httpStatus: Int?,
    val botStatus: String?,
    val latencyMs: Long,
    val botElapsedMs: Long?,
    val queueMs: Long?,
    val searchMs: Long?,
    val rerankMs: Long?,
    val generationMs: Long?,
    val route: String?,
    val tokensIn: Int?,
    val tokensOut: Int?,
) {
    /** Когда пришёл ответ, мс Unix. */
    val completedAtMs: Long get() = sentAtMs + latencyMs

    /** Пользователь получил ответ по существу: найденный или честное «не нашёл». */
    val answered: Boolean get() = botStatus == "ANSWERED" || botStatus == "NO_INFO"
}
