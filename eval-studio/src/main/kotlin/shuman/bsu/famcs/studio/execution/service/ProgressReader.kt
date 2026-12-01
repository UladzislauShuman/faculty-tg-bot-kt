package shuman.bsu.famcs.studio.execution.service

import shuman.bsu.famcs.studio.execution.model.ProgressEvent
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path

/**
 * Читает последний прогресс этапа из файла событий проверок. Файл дописывается во время этапа, поэтому читается целиком
 * и берётся последняя разобранная строка нужного этапа (недописанная строка пропускается).
 *
 * @property mapper JSON.
 */
class ProgressReader(
    private val mapper: JsonMapper,
) {
    /**
     * Последнее событие этапа или `null`.
     *
     * @param events файл событий.
     * @param stage название этапа в событиях.
     */
    fun last(
        events: Path,
        stage: String,
    ): ProgressEvent? {
        if (!Files.exists(events)) return null
        return Files
            .readAllLines(events)
            .asReversed()
            .asSequence()
            .mapNotNull { line -> runCatching { mapper.readValue<ProgressEvent>(line) }.getOrNull() }
            .firstOrNull { it.stage == stage }
    }
}
