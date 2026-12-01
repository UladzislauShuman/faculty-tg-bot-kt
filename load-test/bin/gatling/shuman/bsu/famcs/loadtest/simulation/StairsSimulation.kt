package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.constantConcurrentUsers
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker

/**
 * Ступени одновременных пользователей (закрытая модель): на ступени N ровно N вопросов в работе у бота или в его очереди;
 * получив ответ, пользователь уходит, а на его место сразу приходит новый с новым вопросом.
 * Отвечает на вопрос: на какой ступени p95 выходит за цель и начинаются отказы «перегрузка».
 */
class StairsSimulation : BotSimulation("stairs") {
    private val stairs = properties.scenarios.stairs

    override fun phases() = stairs.levels.mapIndexed { i, users ->
        phase(stairs.levelDuration.multipliedBy(i.toLong()), stairs.levelDuration, users.toDouble(), "польз.")
    }

    override fun parameters() = mapOf(
        "Ступени, пользователей" to stairs.levels.joinToString(" → "),
        "Длина ступени" to text(stairs.levelDuration),
        "Пауза между вопросами" to text(stairs.thinkTime),
    )

    init {
        val picker = QuestionPicker(run.questions.pool, repeatShare = 0.0, hotCount = 0, seed = properties.questions.seed)
        val chain = singleQuestion(picker).let { if (stairs.thinkTime.isZero) it else it.pause(stairs.thinkTime) }
        setUp(
            scenario("Ступени").exec(chain).injectClosed(stairs.levels.map { constantConcurrentUsers(it).during(stairs.levelDuration) }),
        ).protocols(protocol)
    }
}
