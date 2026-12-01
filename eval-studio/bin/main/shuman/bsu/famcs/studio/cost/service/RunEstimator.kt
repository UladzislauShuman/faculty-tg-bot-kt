package shuman.bsu.famcs.studio.cost.service

import shuman.bsu.famcs.studio.configuration.properties.StudioProperties
import shuman.bsu.famcs.studio.cost.model.RunEstimate
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.model.StageKind
import shuman.bsu.famcs.studio.run.model.StageStatus
import java.time.Duration

/**
 * Оценка стоимости и времени прогона до запуска.
 *
 * Токены бота на вопрос берутся из последнего завершённого прогона с тем же числом разделов в промпте (главная статья расхода),
 * иначе — из допущений в настройках студии. Токены судьи — из допущений (судья свой расход не пишет).
 * Длительность этапа — средняя по прошлым прогонам, иначе из настроек. Цена модели — из `studio.prices`; локальные модели
 * (`ollama`, `…:14b…`) бесплатны.
 *
 * @property estimates допущения из настроек.
 * @property prices цены моделей.
 */
class RunEstimator(
    private val estimates: StudioProperties.Estimates,
    private val prices: Map<String, StudioProperties.Price>,
) {
    /**
     * Оценка для настроек прогона.
     *
     * @param settings настройки из конструктора.
     * @param snapshot итоговые настройки бота (для числа разделов).
     * @param history прошлые прогоны.
     * @param questionCount вопросов в наборе прогона; `null` — из допущений.
     */
    fun estimate(
        settings: RunSettings,
        snapshot: Map<String, String>,
        history: List<RunManifest>,
        questionCount: Int? = null,
    ): RunEstimate {
        val notes = mutableListOf<String>()
        val topN = snapshot[TOP_N]
        val finished = history.filter { it.status == RunStatus.FINISHED && it.cost.tokensIn > 0 && it.questions > 0 }
        // Опорный прогон: с тем же числом разделов, иначе последний завершённый. У импортированных снимка нет — у них 10 разделов.
        val same = finished.firstOrNull { topN != null && it.snapshot[TOP_N] == topN }
        val reference = same ?: finished.firstOrNull()
        val questions = (questionCount ?: estimates.questions).toLong()
        val baseIn = reference?.let { it.cost.tokensIn / it.questions } ?: estimates.tokensInPerQuestion.toLong()
        val perOut = reference?.let { it.cost.tokensOut / it.questions } ?: estimates.tokensOutPerQuestion.toLong()
        // Разделы в промпте — главная статья расхода: при другом их числе токены пересчитываются пропорционально.
        val referenceTopN = reference?.snapshot?.get(TOP_N)?.toIntOrNull() ?: estimates.sectionsAtDefault
        val targetTopN = topN?.toIntOrNull() ?: referenceTopN
        val perIn = if (same != null) baseIn else baseIn * targetTopN / referenceTopN
        notes += when {
            same != null -> {
                "Токены бота — как в прогоне ${same.id}: $perIn на вопрос"
            }

            reference != null -> {
                "Токены бота — по прогону ${reference.id} ($baseIn на вопрос при $referenceTopN разделах), на $targetTopN разделов: $perIn"
            }

            else -> {
                "Токены бота — допущение: $perIn на вопрос при $targetTopN разделах"
            }
        }
        val botIn = perIn * questions
        val botOut = perOut * questions
        val judgeIn = if (settings.judge) estimates.judgeTokensInPerAnswer * questions else 0
        val judgeOut = if (settings.judge) estimates.judgeTokensOutPerAnswer * questions else 0
        if (settings.judge) notes += "Судья — допущение: ${estimates.judgeTokensInPerAnswer} токенов на ответ (3 проверки)"
        // Классификатор и переписывание считаются по цене модели ответа: их доля в токенах вопроса мала.
        val usd = listOf(cost(settings.models.answer, botIn, botOut), cost(settings.models.judge, judgeIn, judgeOut))
            .let { parts -> if (parts.any { it == null }) null else parts.sumOf { it!! } }
        if (usd == null) notes += "Цена модели неизвестна: добавьте её в studio.prices"
        // Этапы с вопросами (сбор, судья) пересчитываются на размер набора: прошлые длительности — на полном наборе.
        val scale = questions.toDouble() / estimates.questions
        val stageSeconds = StageKind.entries
            .filter { settings.judge || it != StageKind.JUDGE }
            .associate { kind ->
                val base = expectedSeconds(kind, history)
                kind.name to if (kind == StageKind.COLLECT || kind == StageKind.JUDGE) (base * scale).toLong() else base
            }
        return RunEstimate(usd, botIn + judgeIn, botOut + judgeOut, stageSeconds.values.sum(), stageSeconds, notes)
    }

    /**
     * Ожидаемая длительность этапа: средняя по успешным этапам прошлых прогонов, иначе из настроек.
     *
     * @param kind этап.
     * @param history прошлые прогоны.
     */
    fun expectedSeconds(
        kind: StageKind,
        history: List<RunManifest>,
    ): Long {
        val past = history
            .flatMap { it.stages }
            .filter { it.kind == kind && it.status == StageStatus.DONE && it.startedAt != null && it.finishedAt != null }
            .map { Duration.between(it.startedAt, it.finishedAt).seconds }
            .take(RECENT)
        return if (past.isNotEmpty()) past.average().toLong() else estimates.stageSeconds[kind.name] ?: DEFAULT_STAGE_SECONDS
    }

    /**
     * Стоимость токенов модели: `null`, если цена неизвестна; 0 у локальных моделей.
     *
     * @param model имя модели.
     * @param tokensIn токены на вход.
     * @param tokensOut токены на выход.
     */
    fun cost(
        model: String,
        tokensIn: Long,
        tokensOut: Long,
    ): Double? {
        if (tokensIn == 0L && tokensOut == 0L) return 0.0
        if (LOCAL.containsMatchIn(model)) return 0.0
        val price = prices[model] ?: return null
        return (tokensIn * price.input + tokensOut * price.output) / MILLION
    }

    private companion object {
        const val TOP_N = "bot.knowledge.reranker.top-n"
        const val MILLION = 1_000_000.0
        const val RECENT = 5
        const val DEFAULT_STAGE_SECONDS = 60L

        /** Признаки локальной модели Ollama: тег размера или квантования после двоеточия. */
        val LOCAL = Regex(":(\\d+b|latest|.*q\\d)", RegexOption.IGNORE_CASE)
    }
}
