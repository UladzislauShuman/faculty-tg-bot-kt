package shuman.bsu.famcs.studio.catalog.service

import shuman.bsu.famcs.studio.catalog.model.QaSetInfo
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Наборы вопросов бота (`eval/qa-set*.yaml`) с числом вопросов: для выбора в конструкторе и для оценки стоимости.
 * Вопрос — строка `- q:` (одиночный вопрос или шаг диалога): так набор читает и проверка бота.
 *
 * @property ragDir папка бота.
 */
class QaSetCatalog(
    private val ragDir: Path,
) {
    /** Наборы по имени файла. */
    fun all(): List<QaSetInfo> {
        val dir = ragDir.resolve(EVAL)
        if (!Files.exists(dir)) return emptyList()
        return dir.listDirectoryEntries("qa-set*.yaml").sortedBy { it.name }.map { info("$EVAL/${it.name}") }
    }

    /**
     * Набор по пути; число вопросов 0, если файла нет.
     *
     * @param path путь относительно папки бота.
     */
    fun info(path: String): QaSetInfo {
        val file = ragDir.resolve(path).normalize()
        require(file.startsWith(ragDir.resolve(EVAL))) { "Набор вопросов должен лежать в $EVAL/: $path" }
        if (!Files.exists(file)) return QaSetInfo(path, 0, "файла нет")
        val lines = Files.readAllLines(file)
        val description = lines.takeWhile { it.startsWith("#") }.joinToString(" ") { it.removePrefix("#").trim() }
        return QaSetInfo(path, lines.count { QUESTION.matches(it) }, description)
    }

    private companion object {
        const val EVAL = "eval"
        val QUESTION = Regex("\\s*-\\s+q:.*")
    }
}
