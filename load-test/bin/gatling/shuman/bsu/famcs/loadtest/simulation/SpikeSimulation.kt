package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.atOnceUsers
import io.gatling.javaapi.core.CoreDsl.constantUsersPerSec
import io.gatling.javaapi.core.CoreDsl.nothingFor
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import java.time.Duration

/**
 * Всплеск: N вопросов в одну секунду (например, рассылка в чате курса), затем слабый поток.
 * Показывает, сколько вопросов пика очередь примет, сколько отклонит и за сколько разберёт остальные.
 * Отрезок «всплеск» длится секунду: пропускная способность по нему не считается, смотреть время ответа и статусы.
 */
class SpikeSimulation : BotSimulation("spike") {
    private val spike = properties.scenarios.spike

    override fun phases() = listOf(
        phase(Duration.ZERO, SPIKE_WINDOW, spike.users.toDouble(), "вопросов разом", "всплеск ${spike.users}"),
        phase(SPIKE_WINDOW, spike.afterDuration, spike.afterRate, "вопр/с", "после всплеска ${label(spike.afterRate, "вопр/с")}"),
    )

    override fun parameters() = mapOf(
        "Всплеск" to "${spike.users} вопросов разом",
        "После всплеска" to "${label(spike.afterRate, "вопр/с")} × ${text(spike.afterDuration)}",
    )

    init {
        val picker = QuestionPicker(run.questions.pool, repeatShare = 0.0, hotCount = 0, seed = properties.questions.seed)
        setUp(
            scenario("Всплеск").exec(singleQuestion(picker)).injectOpen(
                atOnceUsers(spike.users),
                nothingFor(SPIKE_WINDOW),
                constantUsersPerSec(spike.afterRate).during(spike.afterDuration),
            ),
        ).protocols(protocol)
    }

    private companion object {
        val SPIKE_WINDOW: Duration = Duration.ofSeconds(1)
    }
}
