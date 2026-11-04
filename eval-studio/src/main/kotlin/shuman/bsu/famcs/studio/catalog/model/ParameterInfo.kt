package shuman.bsu.famcs.studio.catalog.model

/**
 * Параметр настроек бота из `application.yaml`.
 *
 * @property key полный ключ (`bot.knowledge.reranker.top-n`).
 * @property value значение в файле как есть (может содержать `${ПЕРЕМЕННАЯ:умолчание}`).
 * @property description подпись из комментариев над ключом.
 * @property overridable можно ли переопределить в конструкторе (списки объектов и ключи-словари — нельзя).
 * @property profile из какого файла значение: `base` или имя профиля (`qwen`).
 */
data class ParameterInfo(
    val key: String,
    val value: String,
    val description: String,
    val overridable: Boolean,
    val profile: String,
)
