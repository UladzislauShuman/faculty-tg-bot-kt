package shuman.bsu.famcs.loadtest.question.model

/**
 * Выбранный вопрос.
 *
 * @property text текст вопроса.
 * @property kind первый раз, популярный повтор или второй круг.
 */
data class PickedQuestion(
    val text: String,
    val kind: QuestionKind,
)
