package shuman.bsu.famcs.loadtest.request

import io.gatling.javaapi.core.ChainBuilder
import io.gatling.javaapi.core.CoreDsl.StringBody
import io.gatling.javaapi.core.CoreDsl.exec
import io.gatling.javaapi.core.CoreDsl.jsonPath
import io.gatling.javaapi.core.CoreDsl.responseTimeInMillis
import io.gatling.javaapi.core.Session
import io.gatling.javaapi.http.HttpDsl.http
import io.gatling.javaapi.http.HttpDsl.status
import shuman.bsu.famcs.loadtest.question.model.QuestionKind
import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import shuman.bsu.famcs.loadtest.run.service.BotClient
import shuman.bsu.famcs.loadtest.run.service.LoadRun

/**
 * Один вопрос боту: `POST /api/v1/ask` с трассой, разбор ответа, запись итога.
 * Берёт из сессии `userId`, `question`, `kind` и (для диалога) `step`.
 * Запрос помечается в Gatling как неудачный (KO), если бот не дал ответа по существу (`OVERLOADED`, `ERROR` …):
 * так отказы видны и в отчёте Gatling. Значения сохраняются до последней проверки: она прерывает остальные.
 *
 * @param run текущий прогон.
 */
class AskChain(
    private val run: LoadRun,
) {
    /**
     * @param requestName имя запроса в отчёте Gatling.
     * @return цепочка: очистка прошлых значений → вопрос → запись итога.
     */
    fun build(requestName: String): ChainBuilder = exec { session -> session.removeAll(*SAVED).set(SENT_AT, System.currentTimeMillis()) }
        .exec(
            http(requestName)
                .post("/api/v1/ask")
                .queryParam("trace", run.properties.target.trace)
                .header("X-Api-Key", run.apiKey)
                .header("Content-Type", "application/json")
                .body(
                    StringBody { session ->
                        BotClient.body(session.getLong("userId"), requireNotNull(session.getString("question")) { "В сессии нет вопроса" })
                    },
                ).requestTimeout(run.properties.target.requestTimeout)
                .check(
                    status().saveAs(HTTP_STATUS),
                    responseTimeInMillis().saveAs(RESPONSE_TIME),
                    jsonPath("$.status").optional().saveAs(BOT_STATUS),
                    jsonPath("$.elapsedMs").optional().saveAs(BOT_ELAPSED),
                    jsonPath("$.trace.queueMs").optional().saveAs(QUEUE),
                    jsonPath("$.trace.searchMs").optional().saveAs(SEARCH),
                    jsonPath("$.trace.rerankMs").optional().saveAs(RERANK),
                    jsonPath("$.trace.generationMs").optional().saveAs(GENERATION),
                    jsonPath("$.trace.route").optional().saveAs(ROUTE),
                    jsonPath("$.trace.tokensIn").optional().saveAs(TOKENS_IN),
                    jsonPath("$.trace.tokensOut").optional().saveAs(TOKENS_OUT),
                    jsonPath("$.status").`in`("ANSWERED", "NO_INFO"),
                ),
        ).exec { session ->
            run.record(toRecord(session))
            session
        }

    /** Итог запроса из сессии; отсутствующее значение — `null`. */
    private fun toRecord(session: Session): RequestRecord {
        val sentAt = session.getLong(SENT_AT)
        return RequestRecord(
            sentAtMs = sentAt,
            userId = session.getLong("userId"),
            kind = QuestionKind.valueOf(requireNotNull(session.getString("kind")) { "В сессии нет типа вопроса" }),
            step = session.long("step")?.toInt() ?: 1,
            httpStatus = session.long(HTTP_STATUS)?.toInt(),
            botStatus = session.getString(BOT_STATUS),
            latencyMs = session.long(RESPONSE_TIME) ?: (System.currentTimeMillis() - sentAt),
            botElapsedMs = session.long(BOT_ELAPSED),
            queueMs = session.long(QUEUE),
            searchMs = session.long(SEARCH),
            rerankMs = session.long(RERANK),
            generationMs = session.long(GENERATION),
            route = session.getString(ROUTE),
            tokensIn = session.long(TOKENS_IN)?.toInt(),
            tokensOut = session.long(TOKENS_OUT)?.toInt(),
        )
    }

    /** Число из сессии: jsonPath сохраняет текст, счётчик цикла — число. */
    private fun Session.long(key: String): Long? = if (contains(key)) get<Any>(key)?.toString()?.toLongOrNull() else null

    private companion object {
        const val SENT_AT = "sentAt"
        const val HTTP_STATUS = "httpStatus"
        const val RESPONSE_TIME = "responseTime"
        const val BOT_STATUS = "botStatus"
        const val BOT_ELAPSED = "botElapsed"
        const val QUEUE = "queueMs"
        const val SEARCH = "searchMs"
        const val RERANK = "rerankMs"
        const val GENERATION = "generationMs"
        const val ROUTE = "route"
        const val TOKENS_IN = "tokensIn"
        const val TOKENS_OUT = "tokensOut"

        /** Значения прошлого вопроса того же пользователя (диалог): иначе неудачный ответ унаследовал бы их. */
        val SAVED =
            arrayOf(HTTP_STATUS, RESPONSE_TIME, BOT_STATUS, BOT_ELAPSED, QUEUE, SEARCH, RERANK, GENERATION, ROUTE, TOKENS_IN, TOKENS_OUT)
    }
}
