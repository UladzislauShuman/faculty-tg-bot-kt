package shuman.bsu.famcs.studio.legacy

import io.github.oshai.kotlinlogging.KotlinLogging
import org.yaml.snakeyaml.Yaml
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunModels
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.repository.RunRepository
import shuman.bsu.famcs.studio.run.service.RunSummarizer
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.ZoneId

private val log = KotlinLogging.logger {}

/**
 * Перенос старых прогонов из `out/` в студию: ответы и оценки копируются в `heavy/`, итог считается тем же кодом, что у новых.
 * Метка, заметка и судья — из `legacy-runs.yaml` (снимков настроек у старых прогонов нет). Уже перенесённые пропускаются.
 *
 * @property legacyDir папка `out/`.
 * @property runs хранилище.
 * @property summarizer подсчёт итога.
 * @property mapper JSON.
 * @property zone часовой пояс для даты прогона.
 */
class LegacyRunImporter(
    private val legacyDir: Path,
    private val runs: RunRepository,
    private val summarizer: RunSummarizer,
    private val mapper: JsonMapper,
    private val zone: ZoneId,
) {
    /**
     * Переносит прогоны из описания.
     *
     * @param catalogYaml содержимое `legacy-runs.yaml`.
     * @return сколько прогонов перенесено.
     */
    fun import(catalogYaml: String): Int {
        val catalog = Yaml().load<Map<String, Map<String, String>>>(catalogYaml).orEmpty()
        var imported = 0
        catalog.entries.forEachIndexed { index, (relative, info) ->
            val judged = legacyDir.resolve(relative)
            val id = "import_" + relative.removeSuffix(".jsonl").replace("/", "_").replace("e2e_judged", "j")
            if (!Files.exists(judged) || runs.find(id) != null) return@forEachIndexed
            val heavy = runs.heavyDir(id)
            Files.createDirectories(heavy)
            Files.copy(judged, heavy.resolve(RunSummarizer.JUDGED), StandardCopyOption.REPLACE_EXISTING)
            val answers = judged.resolveSibling("e2e_answers.jsonl")
            if (Files.exists(answers)) Files.copy(answers, heavy.resolve(RunSummarizer.ANSWERS), StandardCopyOption.REPLACE_EXISTING)
            val date = DATE.find(relative)?.value?.let(LocalDate::parse) ?: LocalDate.now(zone)
            runs.save(
                RunManifest(
                    id = id,
                    createdAt = date.atStartOfDay(zone).toInstant().plusSeconds(index.toLong()),
                    status = RunStatus.FINISHED,
                    settings = RunSettings(
                        label = info["label"] ?: relative,
                        note = listOfNotNull(info["note"], "Импорт из out/$relative.").joinToString(" "),
                        profile = "",
                        models = RunModels(
                            answer = mostCommonModel(answers) ?: "неизвестно",
                            fast = "неизвестно",
                            judge =
                                info["judge"] ?: "неизвестно",
                        ),
                        parallelism = 1,
                    ),
                    imported = true,
                    source = "out/$relative",
                ),
            )
            summarizer.summarize(id)
            imported++
        }
        if (imported > 0) log.info { "Перенесено старых прогонов: $imported" }
        return imported
    }

    /** Самая частая модель ответа в файле ответов. */
    private fun mostCommonModel(answers: Path): String? {
        if (!Files.exists(answers)) return null
        return Files
            .readAllLines(answers)
            .filter { it.isNotBlank() }
            .mapNotNull { mapper.readTree(it)["model"]?.takeUnless { m -> m.isNull }?.asString() }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }

    private companion object {
        val DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    }
}
