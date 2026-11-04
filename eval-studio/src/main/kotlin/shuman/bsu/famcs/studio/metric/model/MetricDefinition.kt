package shuman.bsu.famcs.studio.metric.model

/**
 * Описание метрики из реестра `metrics.yaml`: как называется, что значит, в чём меряется, что лучше.
 *
 * @property id идентификатор (ключ в `run.json`).
 * @property name короткое название.
 * @property help пояснение простыми словами: что считается и как читать (показывается по кнопке «?»).
 * @property unit единица: `percent` (доля 0–1, показывается в процентах), `seconds`, `count`, `tokens`.
 * @property better что лучше: `higher`, `lower` или `none`.
 * @property group раздел на странице прогона.
 */
data class MetricDefinition(
    val id: String,
    val name: String,
    val help: String,
    val unit: String,
    val better: String,
    val group: String,
)
