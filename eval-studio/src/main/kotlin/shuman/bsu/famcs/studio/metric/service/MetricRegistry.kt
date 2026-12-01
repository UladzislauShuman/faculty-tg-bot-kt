package shuman.bsu.famcs.studio.metric.service

import org.yaml.snakeyaml.Yaml
import shuman.bsu.famcs.studio.metric.model.MetricDefinition

/**
 * Реестр метрик из `metrics.yaml` (ресурс студии). Новая метрика: описать здесь и посчитать в [MetricsCalculator];
 * у старых прогонов она появится после пересчёта, если для неё хватает данных, иначе останется пустой.
 *
 * @property definitions метрики в порядке показа.
 */
class MetricRegistry(
    val definitions: List<MetricDefinition>,
) {
    companion object {
        /** Читает реестр из YAML: список объектов с полями [MetricDefinition]. */
        fun fromYaml(text: String): MetricRegistry {
            val rows = Yaml().load<List<Map<String, Any?>>>(text).orEmpty()
            return MetricRegistry(
                rows.map {
                    MetricDefinition(
                        id = it.getValue("id").toString(),
                        name = it.getValue("name").toString(),
                        help = it.getValue("help").toString().trim(),
                        unit = it["unit"]?.toString() ?: "count",
                        better = it["better"]?.toString() ?: "none",
                        group = it["group"]?.toString() ?: "Прочее",
                    )
                },
            )
        }
    }
}
