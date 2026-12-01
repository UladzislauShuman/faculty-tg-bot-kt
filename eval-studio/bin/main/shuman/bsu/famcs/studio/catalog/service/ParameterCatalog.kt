package shuman.bsu.famcs.studio.catalog.service

import shuman.bsu.famcs.studio.catalog.model.ParameterInfo
import java.nio.file.Files
import java.nio.file.Path

/**
 * Каталог параметров бота: `application.yaml` и файл профиля (`application-qwen.yaml`) с подписями.
 *
 * Читается из исходников бота при каждом запросе: новый параметр в коде сразу виден в конструкторе студии, без её правки.
 *
 * @property resources папка `src/main/resources` бота.
 * @property parser разбор YAML с комментариями.
 */
class ParameterCatalog(
    private val resources: Path,
    private val parser: YamlCommentParser,
) {
    /**
     * Параметры с учётом профиля: значение профиля заменяет основное, подпись берётся непустая.
     *
     * @param profile профиль моделей (`qwen`); пусто — только основной файл.
     */
    fun parameters(profile: String): List<ParameterInfo> {
        val base = parser.parse(read("application.yaml"), "base").associateBy { it.key }.toMutableMap()
        if (profile.isNotBlank()) {
            val file = "application-$profile.yaml"
            if (Files.exists(resources.resolve(file))) {
                parser.parse(read(file), profile).forEach { p ->
                    base[p.key] = p.copy(description = p.description.ifBlank { base[p.key]?.description.orEmpty() })
                }
            }
        }
        return base.values.toList()
    }

    /**
     * Итоговые настройки прогона: значения из файлов, переменные `${…}` подставлены, переопределения применены.
     * Секреты не подставляются: переменные без значения остаются как есть (`${QWEN_API_KEY}`).
     *
     * @param profile профиль моделей.
     * @param overrides переопределения из конструктора.
     * @param environment переменные, которые студия задаёт боту (модели, резерв).
     */
    fun snapshot(
        profile: String,
        overrides: Map<String, String>,
        environment: Map<String, String>,
    ): Map<String, String> {
        val values = parameters(profile).associate { it.key to resolve(it.value, environment) }.toMutableMap()
        values.putAll(overrides)
        return values.toSortedMap()
    }

    /** Подставляет `${ИМЯ:умолчание}`: значение из [environment], иначе умолчание, иначе оставляет как есть. */
    private fun resolve(
        value: String,
        environment: Map<String, String>,
    ): String = PLACEHOLDER.replace(value) { m ->
        environment[m.groupValues[1]] ?: m.groups[2]?.value?.let { resolve(it, environment) } ?: m.value
    }

    private fun read(file: String): String = Files.readString(resources.resolve(file))

    private companion object {
        val PLACEHOLDER = Regex("\\$\\{([A-Z0-9_]+)(?::((?:[^{}]|\\$\\{[^}]*})*))?}")
    }
}
