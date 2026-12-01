package shuman.bsu.famcs.studio.run.repository

import shuman.bsu.famcs.studio.run.model.QuestionResult
import shuman.bsu.famcs.studio.run.model.RunManifest
import java.nio.file.Path

/** Хранилище прогонов. Сейчас — папки в `runs/` без базы данных (ADR-011): удалить базу и потерять отчёты нельзя. */
interface RunRepository {
    /** Все прогоны, новые первыми. */
    fun findAll(): List<RunManifest>

    /** Прогон по идентификатору или `null`. */
    fun find(id: String): RunManifest?

    /** Сохраняет `run.json` прогона (создаёт папку, если её нет). */
    fun save(run: RunManifest)

    /**
     * Меняет прогон под блокировкой: прочитать, изменить, записать. Исполнитель и интерфейс правят один файл.
     *
     * @return изменённый прогон или `null`, если его нет.
     */
    fun update(
        id: String,
        change: (RunManifest) -> RunManifest,
    ): RunManifest?

    /** Итог по вопросам прогона (`questions.jsonl`). */
    fun questions(id: String): List<QuestionResult>

    /** Записывает итог по вопросам. */
    fun saveQuestions(
        id: String,
        questions: List<QuestionResult>,
    )

    /** Папка прогона. */
    fun dir(id: String): Path

    /** Папка тяжёлых данных прогона (не в git). */
    fun heavyDir(id: String): Path = dir(id).resolve(HEAVY)

    /** Свободный идентификатор для нового прогона с меткой. */
    fun newId(label: String): String

    companion object {
        /** Подпапка тяжёлых данных. */
        const val HEAVY = "heavy"
    }
}
