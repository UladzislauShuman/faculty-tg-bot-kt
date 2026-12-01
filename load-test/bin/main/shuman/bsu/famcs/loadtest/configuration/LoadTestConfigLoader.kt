package shuman.bsu.famcs.loadtest.configuration

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import com.fasterxml.jackson.module.kotlin.kotlinModule
import shuman.bsu.famcs.loadtest.configuration.properties.LoadTestProperties
import java.nio.file.Path
import java.time.Duration

/**
 * Загружает `load-test.yaml` и накладывает переопределения из свойств `load.<путь>=<значение>`
 * (их передаёт Gradle из `-Pload.…`): один сценарий запускается с разными параметрами без правки файла.
 */
class LoadTestConfigLoader {
    private val mapper = YAMLMapper
        .builder()
        .addModule(kotlinModule())
        .addModule(SimpleModule().addDeserializer(Duration::class.java, DurationTextDeserializer()))
        .propertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE)
        // -Pload.scenarios.stairs.levels=10 — одно значение без запятой тоже список.
        .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
        .build()

    /**
     * @param file путь к `load-test.yaml`.
     * @param overrides свойства вида `load.scenarios.repeats.repeat-share` → `0.5`; служебные `load.config` и `load.project-dir` пропускаются.
     * @return параметры прогона.
     */
    fun load(
        file: Path,
        overrides: Map<String, String> = emptyMap(),
    ): LoadTestProperties {
        val tree = mapper.readTree(file.toFile()) as ObjectNode
        overrides
            .filterKeys { it.startsWith(PREFIX) && it !in SERVICE_KEYS }
            .forEach { (key, value) -> override(tree, key.removePrefix(PREFIX).split('.'), value) }
        return mapper.treeToValue(tree, LoadTestProperties::class.java)
    }

    /**
     * Записывает значение по пути в дереве конфига. Значение с запятой становится списком.
     *
     * @param tree корень конфига.
     * @param path путь ключей, например `scenarios`, `repeats`, `repeat-share`.
     * @param value текст значения: числа и длительности Jackson приводит сам.
     */
    private fun override(
        tree: ObjectNode,
        path: List<String>,
        value: String,
    ) {
        val parent = path.dropLast(1).fold(tree) { node, key -> node.withObjectProperty(key) }
        if (value.contains(',')) {
            parent.putArray(path.last()).also { array -> value.split(',').forEach { array.add(it.trim()) } }
        } else {
            parent.set<ObjectNode>(path.last(), JsonNodeFactory.instance.textNode(value))
        }
    }

    private companion object {
        const val PREFIX = "load."
        val SERVICE_KEYS = setOf("load.config", "load.project-dir")
    }
}
