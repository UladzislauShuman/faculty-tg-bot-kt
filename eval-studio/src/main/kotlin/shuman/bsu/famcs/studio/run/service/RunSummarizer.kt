package shuman.bsu.famcs.studio.run.service

import shuman.bsu.famcs.studio.cost.service.RunEstimator
import shuman.bsu.famcs.studio.metric.service.MetricsCalculator
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.repository.RunRepository
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/**
 * Итог прогона по файлам в `heavy/`: вопросы (`questions.jsonl`), метрики, токены и стоимость в `run.json`.
 * Тот же код считает итог новых прогонов и пересчитывает старые (импорт, новая метрика).
 *
 * @property runs хранилище прогонов.
 * @property calculator подсчёт метрик.
 * @property estimator цены моделей.
 * @property mapper JSON.
 */
class RunSummarizer(
    private val runs: RunRepository,
    private val calculator: MetricsCalculator,
    private val estimator: RunEstimator,
    private val mapper: JsonMapper,
) {
    /**
     * Пересчитывает итог прогона и сохраняет его.
     *
     * @param id прогон.
     * @return прогон с метриками или `null`, если его нет.
     */
    fun summarize(id: String): RunManifest? {
        val heavy = runs.heavyDir(id)
        val answers = readJsonl(heavy.resolve(ANSWERS)).associateBy { it["id"].asInt() }
        // Без судьи итог строится по ответам: вердикты пустые, но время, токены и сбои считаются.
        val judged = readJsonl(heavy.resolve(JUDGED)).ifEmpty { answers.values.toList() }
        val questions = calculator.questions(judged, answers)
        runs.saveQuestions(id, questions)
        val metrics = calculator.metrics(questions)
        return runs.update(id) { run ->
            val tokensIn = questions.sumOf { it.tokensIn.toLong() }
            val tokensOut = questions.sumOf { it.tokensOut.toLong() }
            run.copy(
                metrics = metrics,
                questions = questions.size,
                cost = run.cost.copy(
                    tokensIn = tokensIn,
                    tokensOut = tokensOut,
                    actualUsd = estimator.cost(run.settings.models.answer, tokensIn, tokensOut),
                ),
            )
        }
    }

    /** Строки JSONL файла; нет файла — пусто. */
    private fun readJsonl(file: Path): List<JsonNode> =
        if (Files.exists(file)) Files.readAllLines(file).filter { it.isNotBlank() }.map { mapper.readTree(it) } else emptyList()

    companion object {
        /** Ответы бота с трассой (пишет проверка сбора). */
        const val ANSWERS = "answers.jsonl"

        /** Оценки судьи (пишет проверка судьи). */
        const val JUDGED = "e2e_judged.jsonl"
    }
}
