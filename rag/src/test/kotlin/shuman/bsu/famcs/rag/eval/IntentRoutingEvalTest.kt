package shuman.bsu.famcs.rag.eval

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.yaml.snakeyaml.Yaml
import shuman.bsu.famcs.rag.assistant.intent.classifier.GreetingMatcher
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.RuleIntentStage
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentRules
import java.nio.file.Files
import java.nio.file.Path

/**
 * Замер порогов каскада классификатора и слабого поиска без языковых моделей: правила по словам и оценка реранкера лучшего раздела.
 *
 * Три группы запросов:
 * - **ошибки GENERAL** (`eval/general-misroutes.yaml`) — вопросы о факультете, которые модель увела от поиска в прогоне H;
 * - **настоящие GENERAL** (`eval/classifier-cases.yaml`, метка GENERAL) — общие вопросы, которые в RAG попадать не должны;
 * - **вопросы о факультете** — одиночные вопросы `eval/qa-set.yaml`.
 *
 * Что считается:
 * - правила: сколько запросов каждой группы правила отправят в RAG без модели;
 * - проба поиском после GENERAL (`bot.intent.cascade.probe.min-relevance`): при пороге t в RAG вернутся ошибки GENERAL с оценкой ≥ t,
 *   но туда же уйдут и настоящие общие вопросы с оценкой ≥ t;
 * - слабый поиск (`bot.rag.weak-search-threshold`): при пороге t вопросы о факультете с оценкой < t не получат ответа по документам.
 *
 * Поиск — как в приложении (время вопроса, словарь, реранкер). Правила частично подобраны по ошибкам прогона H, поэтому строка
 * «ошибки GENERAL» для правил завышена. Отчёт: `build/reports/eval/intent_routing.md`.
 * Нужны Qdrant бота с индексом и файлы моделей. Запуск: `./gradlew evalTest --tests '*IntentRoutingEvalTest'`.
 */
@Tag("eval")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IntentRoutingEvalTest {
    private lateinit var stack: EvalStack

    /** Запрос группы, решение правил и лучшая оценка поиска. */
    private data class Probe(
        val text: String,
        val rules: Intent?,
        val best: Double,
    )

    @BeforeAll
    fun start() {
        stack = EvalStack()
    }

    @AfterAll
    fun stop() = stack.close()

    @Test
    fun `правила, проба поиском и слабый поиск на трёх группах запросов`() = runBlocking {
        val rules = RuleIntentStage(
            IntentRules.fromYaml(
                requireNotNull(javaClass.getResourceAsStream("/intent-rules.yaml")).use { it.readBytes().toString(Charsets.UTF_8) },
            ),
            GreetingMatcher(),
        )
        val retriever = stack.retriever(
            ranking = stack.temporalRanking(),
            temporal = stack.properties.ranking.temporalEnabled,
            withGlossary = stack.properties.glossary.enabled,
        )

        val misroutes = yamlTexts("eval/general-misroutes.yaml") { true }
        val general = yamlTexts("eval/classifier-cases.yaml") { it["label"] == "GENERAL" }
        val faculty = QaSetLoader
            .load(Path.of(System.getProperty("eval.qaSet", "eval/qa-set.yaml")))
            .filter { it.standalone }
            .map { it.question }

        val groups = linkedMapOf("ошибки GENERAL" to misroutes, "настоящие GENERAL" to general, "вопросы о факультете" to faculty)
        val total = groups.values.sumOf { it.size }
        val progress = EvalProgress("Каскад: правила и оценки поиска", total, every = 20)
        val measured = groups.mapValues { (_, texts) ->
            texts.map { text ->
                progress.step()
                Probe(text, rules.decide(text), retriever.retrieve(text).bestRelevance ?: 0.0)
            }
        }
        progress.finish()

        val report = Path.of("build/reports/eval/intent_routing.md")
        Files.createDirectories(report.parent)
        val text = render(measured)
        Files.writeString(report, text)
        println(text)
        assertTrue(measured.values.all { it.isNotEmpty() })
    }

    /**
     * Читает тексты из YAML-списка записей `{ text: … }`.
     *
     * @param path путь к файлу.
     * @param keep какие записи брать.
     */
    private fun yamlTexts(
        path: String,
        keep: (Map<String, Any?>) -> Boolean,
    ): List<String> = Files
        .newBufferedReader(Path.of(path))
        .use { Yaml().load<List<Map<String, Any?>>>(it) }
        .filter(keep)
        .map { it.getValue("text").toString() }

    /** Отчёт: правила, таблица порогов и оценки каждой ошибки GENERAL. */
    private fun render(measured: Map<String, List<Probe>>): String = buildString {
        fun share(
            part: Int,
            all: Int,
        ) = "$part из $all (${"%.0f".format(100.0 * part / all.coerceAtLeast(1))}%)"
        val misroutes = measured.getValue("ошибки GENERAL")
        val general = measured.getValue("настоящие GENERAL")
        val faculty = measured.getValue("вопросы о факультете")

        appendLine("# Каскад классификатора: правила, проба поиском, слабый поиск")
        appendLine()
        appendLine("## Правила по словам (intent-rules.yaml)")
        appendLine()
        appendLine("| Группа | Правила отправили в RAG | Что это значит |")
        appendLine("|---|---|---|")
        appendLine(
            "| ошибки GENERAL | ${share(
                misroutes.count { it.rules == Intent.RAG },
                misroutes.size,
            )} | исправлено без модели (завышено: правила подбирались по ним) |",
        )
        appendLine(
            "| настоящие GENERAL | ${share(general.count { it.rules == Intent.RAG }, general.size)} | ложные срабатывания: лишний поиск |",
        )
        appendLine(
            "| вопросы о факультете | ${share(
                faculty.count { it.rules == Intent.RAG },
                faculty.size,
            )} | вызов классификатора-модели не нужен |",
        )
        appendLine()
        appendLine("## Пороги по оценке реранкера лучшего раздела")
        appendLine()
        appendLine(
            "| Порог t | Проба: ошибки GENERAL вернулись в RAG (≥ t) | Проба: настоящие GENERAL ушли в RAG (≥ t) | Слабый поиск: вопросы о факультете без ответа (< t) |",
        )
        appendLine("|---|---|---|---|")
        for (t in THRESHOLDS) {
            appendLine(
                "| $t | ${share(
                    misroutes.count { it.best >= t },
                    misroutes.size,
                )} | ${share(general.count { it.best >= t }, general.size)} | " +
                    "${share(faculty.count { it.best < t }, faculty.size)} |",
            )
        }
        appendLine()
        appendLine("## Ошибки GENERAL по отдельности")
        appendLine()
        appendLine("| Запрос | Правила | Лучшая оценка |")
        appendLine("|---|---|---|")
        misroutes.forEach { appendLine("| ${it.text} | ${it.rules ?: "—"} | ${"%.3f".format(it.best)} |") }
        appendLine()
        appendLine("## Настоящие GENERAL с самой высокой оценкой")
        appendLine()
        appendLine("| Запрос | Правила | Лучшая оценка |")
        appendLine("|---|---|---|")
        general
            .sortedByDescending { it.best }
            .take(
                TOP,
            ).forEach { appendLine("| ${it.text} | ${it.rules ?: "—"} | ${"%.3f".format(it.best)} |") }
    }

    private companion object {
        val THRESHOLDS = listOf(0.05, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8)

        /** Сколько настоящих GENERAL с наибольшей оценкой показать в отчёте. */
        const val TOP = 8
    }
}
