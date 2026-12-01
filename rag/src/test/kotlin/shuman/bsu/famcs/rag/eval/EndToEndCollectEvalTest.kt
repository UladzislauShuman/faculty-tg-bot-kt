package shuman.bsu.famcs.rag.eval

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.eval.model.E2eRow
import shuman.bsu.famcs.rag.eval.model.EvalCase
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.assertTrue

/**
 * Сквозной прогон, шаг 1 из 2: все вопросы набора задаются запущенному боту через HTTP-вход с трассой.
 *
 * Результат пишется в `build/reports/eval/e2e_answers.jsonl` и разбирается вторым шагом ([EndToEndJudgeEvalTest]).
 * Шаги разделены намеренно: бот с моделями и судья на локальной модели вместе не помещаются в память.
 * Одиночные вопросы идут от разных тестовых пользователей, шаги сценария — от одного (у него общая история).
 * Вопросы идут параллельно по дорожкам ([LaneRunner]): сценарий целиком — одна дорожка с шагами по порядку, остальное параллельно.
 * `-Peval.parallelism` — сколько дорожек сразу (по умолчанию 4, как `bot.limits.queue.max-concurrent`; 1 — по одному вопросу).
 * `-Peval.maxFailuresInRow` — после стольких отказов бота подряд (`OVERLOADED`, `ERROR`, сбой связи) прогон останавливается
 * (по умолчанию 10; 0 — не останавливаться): обычно это кончившаяся квота модели, и дальше копились бы одни отказы.
 * `-Peval.runDir` — папка прогона студии: ответы пишутся в `heavy/answers.jsonl` этой папки.
 * Нужны: бот с `BOT_HTTP_ENABLED=true`, адрес в `-Peval.botUrl` (по умолчанию http://localhost:8080), ключ в переменной среды `EVAL_API_KEY`.
 */
@Tag("eval")
class EndToEndCollectEvalTest {
    private val mapper: JsonMapper = jacksonMapperBuilder().build()
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    @Test
    fun `вопросы набора проходят через бота`() {
        val baseUrl = System.getProperty("eval.botUrl", "http://localhost:8080")
        val apiKey = requireNotNull(System.getenv("EVAL_API_KEY")) { "Задайте EVAL_API_KEY: ключ HTTP-входа бота" }
        val cases = QaSetLoader.load(Path.of(System.getProperty("eval.qaSet", "eval/qa-set.yaml")))
        // Свежие номера пользователей: чужая история и суточные лимиты прошлых прогонов не мешают.
        val base = System.currentTimeMillis() / 1000 * 1000
        val scenarioUsers = cases
            .mapNotNull { it.scenario }
            .distinct()
            .withIndex()
            .associate { (i, name) -> name to base + i }

        val parallelism = System.getProperty("eval.parallelism", DEFAULT_PARALLELISM).toInt()
        val maxFailuresInRow = System.getProperty("eval.maxFailuresInRow", DEFAULT_MAX_FAILURES_IN_ROW).toInt()
        val progress = EvalProgress("Сбор ответов", cases.size)
        println("Сбор ответов: дорожек сразу $parallelism, остановка после $maxFailuresInRow отказов подряд")
        val statuses = mutableMapOf<String, Int>()
        val tokens = LongArray(2)
        val runner = LaneRunner<EvalCase, E2eRow>(parallelism, maxFailuresInRow) { it.status in FAILURE_STATUSES }
        val outcome = runner.run(
            lanes = LaneRunner.lanesOf(cases, { it.scenario }, { it.step }),
            onResult = { _, row ->
                statuses.merge(row.status, 1, Int::plus)
                tokens[0] += row.tokensIn.toLong()
                tokens[1] += row.tokensOut.toLong()
                progress.step {
                    "статусы ${statuses.entries.joinToString { "${it.key} ${it.value}" }}, токены ${tokens[0]}/${tokens[1]}, " +
                        "последний ответ ${row.elapsedMs / 1000} с"
                }
            },
        ) { case ->
            val userId = case.scenario?.let { scenarioUsers.getValue(it) } ?: (base + 500 + case.id)
            askWithRateLimitRetry(baseUrl, apiKey, userId, case)
        }

        // Строки в порядке набора, как в прежних прогонах: сравнения прогонов идут по номерам вопросов.
        // Прогон из студии (-Peval.runDir) пишет ответы в свою папку, иначе — в build/reports/eval.
        val out =
            System.getProperty("eval.runDir")?.let { Path.of(it, "heavy", "answers.jsonl") }
                ?: Path.of("build/reports/eval/e2e_answers.jsonl")
        Files.createDirectories(out.parent)
        Files.newBufferedWriter(out).use { writer ->
            cases.mapNotNull { outcome.results[it] }.forEach { row ->
                writer.write(mapper.writeValueAsString(row))
                writer.newLine()
            }
        }
        progress.finish("статусы $statuses, токены на вход ${tokens[0]}, на выход ${tokens[1]}")
        check(!outcome.stopped) {
            "Прогон остановлен: $maxFailuresInRow отказов бота подряд (обычно кончилась квота модели). " +
                "Записано ${outcome.results.size} из ${cases.size} ответов в $out; статусы $statuses"
        }
        assertTrue(Files.size(out) > 0)
    }

    /**
     * Задаёт вопрос; если бот ответил «слишком много вопросов подряд», ждёт указанное в ответе время и повторяет.
     * Лимит бота защищает пользователей, а не проверяет качество: в прогоне отказ по лимиту не должен считаться неверным ответом.
     */
    private fun askWithRateLimitRetry(
        baseUrl: String,
        apiKey: String,
        userId: Long,
        case: EvalCase,
    ): E2eRow {
        var row = ask(baseUrl, apiKey, userId, case)
        var attempt = 0
        while (row.status == "RATE_LIMITED" && attempt < MAX_RATE_LIMIT_RETRIES) {
            val seconds = Regex("через (\\d+) с")
                .find(row.answer)
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull() ?: DEFAULT_WAIT_SECONDS
            println("Лимит бота: вопрос ${case.id}, жду $seconds с (попытка ${attempt + 1} из $MAX_RATE_LIMIT_RETRIES)")
            Thread.sleep((seconds + 1) * 1000)
            row = ask(baseUrl, apiKey, userId, case)
            attempt++
        }
        return row
    }

    /** Задаёт один вопрос боту; при сбое связи возвращает строку со статусом `CLIENT_ERROR`, чтобы прогон не прерывался. */
    private fun ask(
        baseUrl: String,
        apiKey: String,
        userId: Long,
        case: EvalCase,
    ): E2eRow = try {
        val body = mapper.writeValueAsString(mapOf("userId" to userId, "text" to case.question))
        val request = HttpRequest
            .newBuilder(URI.create("$baseUrl/api/v1/ask?trace=true"))
            .timeout(Duration.ofSeconds(400))
            .header("Content-Type", "application/json")
            .header("X-Api-Key", apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val tree = mapper.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body())
        val trace = tree["trace"]
        val passages = trace?.get("passages")?.toList().orEmpty()
        E2eRow(
            id = case.id,
            scenario = case.scenario,
            step = case.step,
            question = case.question,
            reference = case.referenceAnswer,
            expectedUrl = case.expectedUrl,
            status = tree["status"].asString(),
            answer = tree["text"]
                .asString()
                .substringBefore("\n\nИсточники:")
                .substringBefore("\n\nВозможно, поможет:")
                .trim(),
            route = trace?.get("route")?.asString(),
            query = trace?.get("query")?.asString(),
            passageUrls = passages.map { it["url"].asString() },
            passageTexts = passages.map { it["text"].asString() },
            elapsedMs = tree["elapsedMs"].asLong(),
            model = trace?.get("model")?.takeUnless { it.isNull }?.asString(),
            candidates = trace?.get("candidates")?.toList().orEmpty().map {
                "${it["url"].asString()}|${it["relevance"]?.asString()}|${it["selected"].asString()}"
            },
            searchMs = trace?.get("searchMs")?.asLong() ?: 0,
            rerankMs = trace?.get("rerankMs")?.asLong() ?: 0,
            generationMs = trace?.get("generationMs")?.asLong() ?: 0,
            tokensIn = trace?.get("tokensIn")?.asInt() ?: 0,
            tokensOut = trace?.get("tokensOut")?.asInt() ?: 0,
            calls = trace
                ?.get("calls")
                ?.toList()
                .orEmpty()
                .map { mapper.convertValue(it, CALL_TYPE) },
        )
    } catch (e: Exception) {
        E2eRow(
            case.id,
            case.scenario,
            case.step,
            case.question,
            case.referenceAnswer,
            case.expectedUrl,
            "CLIENT_ERROR",
            e.message.orEmpty(),
            null,
            null,
            emptyList(),
            emptyList(),
            0,
            null,
        )
    }

    private companion object {
        const val MAX_RATE_LIMIT_RETRIES = 3
        const val DEFAULT_WAIT_SECONDS = 30L
        const val DEFAULT_PARALLELISM = "4"
        const val DEFAULT_MAX_FAILURES_IN_ROW = "10"

        /** Тип строки вызова модели в JSON. */
        val CALL_TYPE = object : tools.jackson.core.type.TypeReference<Map<String, Any?>>() {}

        /** Отказы бота, а не ответы: по ним прогон останавливается, если они идут подряд. */
        val FAILURE_STATUSES = setOf("OVERLOADED", "ERROR", "CLIENT_ERROR")
    }
}
