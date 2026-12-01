package shuman.bsu.famcs.studio.metric.service

import shuman.bsu.famcs.studio.run.model.QuestionResult
import tools.jackson.databind.JsonNode

/**
 * Считает итог по вопросам и метрики прогона из файлов проверки: оценки судьи (`e2e_judged.jsonl`) и ответы бота (`answers.jsonl`).
 *
 * Метрики считаются здесь, а не в проверке: так новую метрику можно досчитать и для старых прогонов, если для неё есть данные.
 * Идентификаторы совпадают с реестром `metrics.yaml`.
 */
class MetricsCalculator {
    /**
     * Итог по вопросам: оценка судьи, дополненная полями ответа (модель, токены, время).
     *
     * @param judged строки оценок судьи.
     * @param answers строки ответов бота по номеру вопроса (может быть пусто у старых прогонов).
     */
    fun questions(
        judged: List<JsonNode>,
        answers: Map<Int, JsonNode>,
    ): List<QuestionResult> = judged.map { j ->
        val id = j["id"].asInt()
        val a = answers[id]
        val status = j.text("status") ?: a?.text("status") ?: "UNKNOWN"
        val correct = j.text("correct") ?: "UNKNOWN"
        val found = j.text("found")?.toDecimal()
        QuestionResult(
            id = id,
            scenario = j.text("scenario"),
            step = j["step"]?.asInt() ?: 0,
            question = j.text("question") ?: a?.text("question").orEmpty(),
            status = status,
            correct = correct,
            grade = j.text("grade"),
            faithful = j.text("faithful"),
            relevant = j.text("relevant"),
            factsShare = j.text("factsShare")?.toDecimal(),
            factsMissing = j["factsMissing"]
                ?.takeIf { it.isArray }
                ?.let { node ->
                    (0 until node.size()).map { node[it].asString() }
                }.orEmpty(),
            needsReview = j["needsReview"]?.asBoolean() ?: false,
            fault = when {
                correct == "PASS" -> null
                status !in ANSWERED -> "сбой"
                correct == "UNKNOWN" -> "судья не знает"
                found != null && found < FOUND -> "поиск"
                else -> "генерация"
            },
            pageHit = j["pageHit"]?.asBoolean(),
            model = a?.text("model"),
            route = a?.text("route"),
            tokensIn = a?.get("tokensIn")?.asInt() ?: 0,
            tokensOut = a?.get("tokensOut")?.asInt() ?: 0,
            elapsedMs = a?.get("elapsedMs")?.asLong(),
        )
    }

    /**
     * Метрики прогона по итогу вопросов. Доли — числа от 0 до 1; `null` — посчитать нельзя (нет данных).
     *
     * @param questions итог по вопросам.
     */
    fun metrics(questions: List<QuestionResult>): Map<String, Double?> {
        if (questions.isEmpty()) return emptyMap()
        val single = questions.filter { it.scenario == null }
        val dialog = questions.filter { it.scenario != null }
        val times = questions.mapNotNull { it.elapsedMs }.sorted()
        val tokens = questions.filter { it.tokensIn > 0 }
        return linkedMapOf(
            "correct" to share(questions) { it.correct == "PASS" },
            "correct_single" to share(single) { it.correct == "PASS" },
            "correct_dialog" to share(dialog) { it.correct == "PASS" },
            "grade_correct" to share(questions.filter { it.grade != null }) { it.grade in CORRECT_GRADES },
            "faithful" to share(questions.filter { it.faithful != null }) { it.faithful == "PASS" },
            "relevant" to share(questions.filter { it.relevant != null }) { it.relevant == "PASS" },
            "no_info" to share(questions) { it.status == "NO_INFO" },
            "refusal" to share(questions.filter { it.grade != null }) { it.grade == "REFUSAL" },
            "failures" to share(questions) { it.status !in ANSWERED },
            "fault_retrieval" to share(questions) { it.fault == "поиск" },
            "fault_generation" to share(questions) { it.fault == "генерация" },
            "page_hit" to share(questions.filter { it.pageHit != null }) { it.pageHit == true },
            "needs_review" to questions.count { it.needsReview }.toDouble(),
            "latency_p50" to times.percentile(HALF)?.div(MS),
            "latency_p95" to times.percentile(P95)?.div(MS),
            "tokens_in_per_question" to tokens.takeIf { it.isNotEmpty() }?.map { it.tokensIn }?.average(),
            "tokens_out_per_question" to tokens.takeIf { it.isNotEmpty() }?.map { it.tokensOut }?.average(),
            "questions" to questions.size.toDouble(),
        )
    }

    /** Доля элементов, для которых условие верно; `null` для пустого списка. */
    private fun <T> share(
        items: List<T>,
        predicate: (T) -> Boolean,
    ): Double? = if (items.isEmpty()) null else items.count(predicate).toDouble() / items.size

    /** Значение перцентиля отсортированного списка или `null`. */
    private fun List<Long>.percentile(p: Double): Double? = if (isEmpty()) null else this[((size - 1) * p).toInt()].toDouble()

    /** Текст поля или `null` (для `null` в JSON тоже). */
    private fun JsonNode.text(field: String): String? = get(field)?.takeUnless { it.isNull }?.asString()

    /** Число из строки с запятой или точкой («0,85»): так его пишет отчёт проверки. */
    private fun String.toDecimal(): Double? = replace(',', '.').toDoubleOrNull()

    private companion object {
        const val FOUND = 0.6
        const val HALF = 0.5
        const val P95 = 0.95
        const val MS = 1000.0
        val ANSWERED = setOf("ANSWERED", "NO_INFO")
        val CORRECT_GRADES = setOf("CORRECT", "CORRECT_PLUS")
    }
}
