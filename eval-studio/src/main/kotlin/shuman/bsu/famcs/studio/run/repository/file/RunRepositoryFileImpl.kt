package shuman.bsu.famcs.studio.run.repository.file

import shuman.bsu.famcs.studio.run.model.QuestionResult
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.repository.RunRepository
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Прогоны в папках: `runs/<id>/run.json` и `runs/<id>/questions.jsonl`.
 *
 * Запись идёт через временный файл и переименование: при сбое на середине записи `run.json` не останется обрезанным.
 * Все операции под одной блокировкой: файлов немного, а исполнитель и интерфейс правят их одновременно.
 *
 * @property root папка прогонов.
 * @property mapper JSON с поддержкой Kotlin.
 * @property clock часы (время в идентификаторе нового прогона).
 */
class RunRepositoryFileImpl(
    private val root: Path,
    private val mapper: JsonMapper,
    private val clock: Clock,
) : RunRepository {
    private val lock = Any()

    override fun findAll(): List<RunManifest> = synchronized(lock) {
        if (!Files.exists(root)) return emptyList()
        root
            .listDirectoryEntries()
            .filter { it.isDirectory() && Files.exists(it.resolve(MANIFEST)) }
            .mapNotNull { read(it.resolve(MANIFEST)) }
            .sortedByDescending { it.createdAt }
    }

    override fun find(id: String): RunManifest? = synchronized(lock) { read(dir(id).resolve(MANIFEST)) }

    override fun save(run: RunManifest) {
        synchronized(lock) { write(dir(run.id).resolve(MANIFEST), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(run)) }
    }

    override fun update(
        id: String,
        change: (RunManifest) -> RunManifest,
    ): RunManifest? = synchronized(lock) {
        val current = find(id) ?: return null
        change(current).also(::save)
    }

    override fun questions(id: String): List<QuestionResult> = synchronized(lock) {
        val file = dir(id).resolve(QUESTIONS)
        if (!Files.exists(file)) return emptyList()
        Files.readAllLines(file).filter { it.isNotBlank() }.map { mapper.readValue<QuestionResult>(it) }
    }

    override fun saveQuestions(
        id: String,
        questions: List<QuestionResult>,
    ) {
        synchronized(lock) {
            write(dir(id).resolve(QUESTIONS), questions.joinToString("\n", postfix = "\n") { mapper.writeValueAsString(it) })
        }
    }

    override fun dir(id: String): Path {
        // Идентификатор приходит и из адреса запроса: только имя папки, без выхода за пределы runs/.
        require(SAFE_ID.matches(id) && id.any { it != '.' }) { "Недопустимый идентификатор прогона: $id" }
        return root.resolve(id)
    }

    override fun newId(label: String): String = synchronized(lock) {
        val slug = label
            .trim()
            .lowercase()
            .replace(NOT_SLUG, "_")
            .trim('_')
            .take(MAX_SLUG)
            .ifBlank { "run" }
        val base = "${LocalDateTime.now(clock).format(STAMP)}_$slug"
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { !Files.exists(root.resolve(it)) }
    }

    /** Читает `run.json`; повреждённый файл пропускается, чтобы один сбой не прятал весь список. */
    private fun read(
        file: Path,
    ): RunManifest? = if (Files.exists(file)) runCatching { mapper.readValue<RunManifest>(file.toFile()) }.getOrNull() else null

    /** Запись через временный файл и атомарное переименование. */
    private fun write(
        file: Path,
        text: String,
    ) {
        Files.createDirectories(file.parent)
        val temp = file.resolveSibling("${file.name}.tmp")
        Files.writeString(temp, text)
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val MANIFEST = "run.json"
        const val QUESTIONS = "questions.jsonl"
        const val MAX_SLUG = 40
        val SAFE_ID = Regex("[A-Za-z0-9А-Яа-яЁё_.-]{1,120}")
        val NOT_SLUG = Regex("[^a-zа-яё0-9]+")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")
    }
}
