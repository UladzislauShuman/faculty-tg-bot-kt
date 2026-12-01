package shuman.bsu.famcs.loadtest.report.model

import shuman.bsu.famcs.loadtest.run.model.Phase

/**
 * Итог одного отрезка прогона. Времена — мс, по вопросам, отправленным в этом отрезке и получившим ответ по существу.
 *
 * @property phase отрезок.
 * @property sent отправлено вопросов.
 * @property statuses сколько вопросов закончилось каждым статусом бота; `HTTP_<код>` и `NO_RESPONSE` — сбой без статуса.
 * @property throughputPerMinute ответов по существу (ANSWERED + NO_INFO), пришедших за отрезок, в минуту.
 * @property latency перцентили времени ответа глазами клиента.
 * @property queue перцентили ожидания места в очереди.
 * @property search перцентили поиска.
 * @property rerank перцентили реранкера.
 * @property generation перцентили генерации.
 * @property botCpuAvgPercent средняя загрузка CPU контейнером бота, % одного ядра.
 * @property botCpuMaxPercent наибольшая загрузка CPU контейнером бота.
 * @property botMemoryMaxBytes наибольшая память контейнера бота.
 * @property llmCallsPerMinute вызовов модели в минуту по моделям (по счётчику заглушки или бота).
 * @property llmTokensPerMinute токенов в минуту по моделям (вход + выход).
 * @property cacheHitShare доля попаданий в кэш поиска; `null` — поиска не было.
 */
data class PhaseStats(
    val phase: Phase,
    val sent: Int,
    val statuses: Map<String, Int>,
    val throughputPerMinute: Double,
    val latency: Percentiles,
    val queue: Percentiles,
    val search: Percentiles,
    val rerank: Percentiles,
    val generation: Percentiles,
    val botCpuAvgPercent: Double?,
    val botCpuMaxPercent: Double?,
    val botMemoryMaxBytes: Double?,
    val llmCallsPerMinute: Map<String, Double>,
    val llmTokensPerMinute: Map<String, Double>,
    val cacheHitShare: Double?,
) {
    /** Доля статуса среди отправленных, 0–1. */
    fun share(status: String): Double = if (sent == 0) 0.0 else (statuses[status] ?: 0).toDouble() / sent
}
