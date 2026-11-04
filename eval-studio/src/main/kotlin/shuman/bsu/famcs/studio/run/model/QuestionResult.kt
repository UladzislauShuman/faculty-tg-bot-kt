package shuman.bsu.famcs.studio.run.model

/**
 * Итог по одному вопросу прогона: строка `questions.jsonl`. Лёгкая часть, которая идёт в git.
 *
 * @property id номер вопроса в наборе.
 * @property scenario сценарий диалога; `null` у одиночных вопросов.
 * @property step шаг сценария.
 * @property question вопрос.
 * @property status статус ответа бота.
 * @property correct итоговый вердикт (`PASS`, `FAIL`, `UNKNOWN`).
 * @property grade класс судьи.
 * @property faithful верность найденным разделам.
 * @property relevant релевантность.
 * @property factsShare доля фактов эталона, найденных в ответе кодом.
 * @property factsMissing ненайденные факты.
 * @property needsReview код и судья расходятся.
 * @property fault причина неверного ответа: `поиск`, `генерация`, `сбой`; `null` у верных.
 * @property pageHit страница из эталона среди найденных.
 * @property model модель ответа.
 * @property route ветка классификатора.
 * @property tokensIn токены на вход.
 * @property tokensOut токены на выход.
 * @property elapsedMs время ответа.
 */
data class QuestionResult(
    val id: Int,
    val scenario: String?,
    val step: Int,
    val question: String,
    val status: String,
    val correct: String,
    val grade: String?,
    val faithful: String?,
    val relevant: String?,
    val factsShare: Double?,
    val factsMissing: List<String>,
    val needsReview: Boolean,
    val fault: String?,
    val pageHit: Boolean?,
    val model: String?,
    val route: String?,
    val tokensIn: Int,
    val tokensOut: Int,
    val elapsedMs: Long?,
)
