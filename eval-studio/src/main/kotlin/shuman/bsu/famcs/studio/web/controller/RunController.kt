package shuman.bsu.famcs.studio.web.controller

import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import shuman.bsu.famcs.studio.execution.service.RunExecutor
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.repository.RunRepository
import shuman.bsu.famcs.studio.run.service.RunSummarizer
import shuman.bsu.famcs.studio.web.dto.MetricComparison
import shuman.bsu.famcs.studio.web.dto.NoteRequest
import shuman.bsu.famcs.studio.web.dto.QuestionDetail
import shuman.bsu.famcs.studio.web.dto.RunComparison
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs

/**
 * Прогоны: список, подробности, вопросы, заметка, остановка, пересчёт, журналы этапов, сравнение двух прогонов.
 *
 * @property runs хранилище.
 * @property executor исполнитель очереди (остановка).
 * @property summarizer пересчёт итога.
 * @property mapper JSON.
 */
@RestController
@RequestMapping("/api/runs")
class RunController(
    private val runs: RunRepository,
    private val executor: RunExecutor,
    private val summarizer: RunSummarizer,
    private val mapper: JsonMapper,
) {
    /** Все прогоны, новые первыми. */
    @GetMapping
    fun list(): List<RunManifest> = runs.findAll()

    /** Прогон целиком. */
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: String,
    ): RunManifest = runs.find(id) ?: notFound(id)

    /** Итог по вопросам прогона. */
    @GetMapping("/{id}/questions")
    fun questions(
        @PathVariable id: String,
    ) = runs.questions(id)

    /** Всё о вопросе: итог, ответ с трассой и промптами, оценка судьи. */
    @GetMapping("/{id}/questions/{question}")
    fun question(
        @PathVariable id: String,
        @PathVariable question: Int,
    ): QuestionDetail {
        val heavy = runs.heavyDir(id)
        return QuestionDetail(
            result = runs.questions(id).firstOrNull { it.id == question },
            answer = findLine(heavy.resolve(RunSummarizer.ANSWERS), question),
            judged = findLine(heavy.resolve(RunSummarizer.JUDGED), question),
        )
    }

    /** Меняет заметку прогона. */
    @PutMapping("/{id}/note")
    fun note(
        @PathVariable id: String,
        @RequestBody request: NoteRequest,
    ): RunManifest = runs.update(id) { it.copy(settings = it.settings.copy(note = request.note)) } ?: notFound(id)

    /** Останавливает идущий прогон или убирает его из очереди. */
    @PostMapping("/{id}/cancel")
    fun cancel(
        @PathVariable id: String,
    ) {
        executor.cancel(id)
    }

    /** Пересчитывает итог прогона по файлам (новая метрика, исправленный подсчёт). */
    @PostMapping("/{id}/summarize")
    fun summarize(
        @PathVariable id: String,
    ): RunManifest = summarizer.summarize(id) ?: notFound(id)

    /** Последние строки журнала этапа. */
    @GetMapping("/{id}/log/{stage}")
    fun log(
        @PathVariable id: String,
        @PathVariable stage: String,
        @RequestParam(defaultValue = "200") lines: Int,
    ): String {
        require(STAGE_LOG.matches(stage)) { "Недопустимое имя журнала: $stage" }
        val file = runs.heavyDir(id).resolve("$stage.log")
        if (!Files.exists(file)) return "Журнала нет."
        return Files.readAllLines(file).takeLast(lines).joinToString("\n")
    }

    /** Сравнение двух прогонов по общим вопросам. */
    @GetMapping("/compare")
    fun compare(
        @RequestParam a: String,
        @RequestParam b: String,
    ): RunComparison {
        val first = runs.find(a) ?: notFound(a)
        val second = runs.find(b) ?: notFound(b)
        val qa = runs.questions(a).associateBy { it.id }
        val qb = runs.questions(b).associateBy { it.id }
        val common = qa.keys.intersect(qb.keys).sorted()
        val lost = common.filter { qa.getValue(it).correct == PASS && qb.getValue(it).correct != PASS }
        val gained = common.filter { qa.getValue(it).correct != PASS && qb.getValue(it).correct == PASS }
        val changed = lost.size + gained.size
        val chi = if (changed == 0) 0.0 else (abs(lost.size - gained.size) - 1.0).coerceAtLeast(0.0).let { it * it } / changed
        val ids = (first.metrics.keys + second.metrics.keys).distinct()
        return RunComparison(
            a = a,
            b = b,
            metrics = ids.map { MetricComparison(it, first.metrics[it], second.metrics[it]) },
            common = common.size,
            lost = lost,
            gained = gained,
            chiSquare = chi,
            sameJudge = first.settings.models.judge == second.settings.models.judge,
        )
    }

    /** Строка JSONL с номером вопроса или `null`. */
    private fun findLine(
        file: Path,
        id: Int,
    ): JsonNode? {
        if (!Files.exists(file)) return null
        return Files.readAllLines(file).asSequence().filter { it.isNotBlank() }.map { mapper.readTree(it) }.firstOrNull {
            it["id"]?.asInt() ==
                id
        }
    }

    private fun notFound(id: String): Nothing = throw ResponseStatusException(HttpStatus.NOT_FOUND, "Прогон $id не найден")

    private companion object {
        const val PASS = "PASS"
        val STAGE_LOG = Regex("[a-z]{3,10}")
    }
}
