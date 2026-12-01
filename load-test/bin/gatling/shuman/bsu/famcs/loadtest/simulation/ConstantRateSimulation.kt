package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.constantUsersPerSec
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import java.time.Duration

/**
 * Постоянный поток (открытая модель): вопросы приходят по расписанию, как от разных людей, независимо от того, успел ли бот ответить.
 * Цель M-3: 1 вопрос/с в течение 10 минут.
 */
class ConstantRateSimulation : BotSimulation("constant") {
    private val constant = properties.scenarios.constant

    override fun phases() = listOf(phase(Duration.ZERO, constant.duration, constant.rate, "вопр/с"))

    override fun parameters() = mapOf("Поток" to label(constant.rate, "вопр/с"), "Длительность" to text(constant.duration))

    init {
        val picker = QuestionPicker(run.questions.pool, repeatShare = 0.0, hotCount = 0, seed = properties.questions.seed)
        setUp(
            scenario(
                "Постоянный поток",
            ).exec(singleQuestion(picker)).injectOpen(constantUsersPerSec(constant.rate).during(constant.duration)),
        ).protocols(protocol)
    }
}
