package shuman.bsu.famcs.loadtest.metrics.model

/**
 * Одно значение метрики в момент снятия.
 *
 * @property atMs когда снято, мс Unix.
 * @property source откуда: `bot`, `stub`, `docker`.
 * @property name имя метрики (как в Prometheus; для docker — `cpu_percent`, `memory_bytes`).
 * @property labels метки (`stage`, `model`, `container` …).
 * @property value значение.
 */
data class MetricSample(
    val atMs: Long,
    val source: String,
    val name: String,
    val labels: Map<String, String>,
    val value: Double,
)
