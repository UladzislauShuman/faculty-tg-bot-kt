package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.constantUsersPerSec
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import java.time.Duration

/**
 * Повторы: постоянный поток, в котором доля вопросов — из короткого списка популярных.
 * Запускается дважды (repeat-share 0 и 0.5), разница — эффект кэша поиска на время ответа и CPU.
 */
class RepeatsSimulation : BotSimulation("repeats") {
    private val repeats = properties.scenarios.repeats

    override fun phases() = listOf(
        phase(Duration.ZERO, repeats.duration, repeats.rate, "вопр/с", "повторы ${(repeats.repeatShare * PERCENT).toInt()}%"),
    )

    override fun parameters() = mapOf(
        "Поток" to "${label(repeats.rate, "вопр/с")} × ${text(repeats.duration)}",
        "Доля повторов" to "${(repeats.repeatShare * PERCENT).toInt()}% из ${repeats.hotQuestions} популярных вопросов",
    )

    init {
        val picker = QuestionPicker(run.questions.pool, repeats.repeatShare, repeats.hotQuestions, properties.questions.seed)
        setUp(
            scenario("Повторы").exec(singleQuestion(picker)).injectOpen(constantUsersPerSec(repeats.rate).during(repeats.duration)),
        ).protocols(protocol)
    }

    private companion object {
        const val PERCENT = 100
    }
}
