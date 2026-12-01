package shuman.bsu.famcs.studio.run.model

/**
 * Модели прогона по ролям.
 *
 * @property answer модель ответа (роль GENERATOR и CHAT).
 * @property fast модель классификатора и переписывания запроса.
 * @property judge модель судьи.
 */
data class RunModels(
    val answer: String,
    val fast: String,
    val judge: String,
)
