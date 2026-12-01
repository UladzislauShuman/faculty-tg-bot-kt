package shuman.bsu.famcs.loadtest.question.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper
import shuman.bsu.famcs.loadtest.question.model.QuestionSet
import java.nio.file.Path

/**
 * Читает наборы вопросов бота (`rag/eval/qa-set*.yaml`): одиночные вопросы и сценарии диалогов. Ответы для нагрузки не нужны.
 * Отложенную выборку (`holdout`) читать запрещено: её не должны видеть ни настройка, ни тесты.
 */
class QuestionSetLoader {
    private val mapper = YAMLMapper()

    /**
     * @param files файлы наборов.
     * @return вопросы всех включённых блоков (`enabled: false` пропускается).
     * @throws IllegalArgumentException путь ведёт в отложенную выборку.
     */
    fun load(files: List<Path>): QuestionSet {
        val blocks = files
            .flatMap { file ->
                require(HOLDOUT !in file.toAbsolutePath().normalize().toString()) { "Отложенную выборку ($HOLDOUT) читать нельзя: $file" }
                mapper.readTree(file.toFile()).toList()
            }.filter { it.path("enabled").asBoolean(true) }
        return QuestionSet(
            singles = blocks.flatMap { block -> block.path("questions").texts() },
            dialogs = blocks.flatMap { block -> block.path("scenarios").map { it.path("steps").texts() } }.filter { it.isNotEmpty() },
        )
    }

    /** Тексты вопросов (`q`) из списка элементов. */
    private fun JsonNode.texts(): List<String> = mapNotNull { item ->
        item
            .path("q")
            .asText(null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private companion object {
        const val HOLDOUT = "holdout"
    }
}
