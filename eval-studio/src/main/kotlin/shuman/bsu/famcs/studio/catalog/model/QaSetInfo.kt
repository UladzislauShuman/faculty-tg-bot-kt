package shuman.bsu.famcs.studio.catalog.model

/**
 * Набор вопросов бота для выбора в конструкторе.
 *
 * @property path путь относительно папки бота (`eval/qa-set.yaml`).
 * @property questions сколько вопросов (одиночные и шаги диалогов вместе).
 * @property description первая строка комментария в начале файла.
 */
data class QaSetInfo(
    val path: String,
    val questions: Int,
    val description: String,
)
