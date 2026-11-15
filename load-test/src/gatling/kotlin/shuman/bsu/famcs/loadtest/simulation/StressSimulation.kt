package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.constantUsersPerSec
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import java.time.Duration

/**
 * Стресс: поток выше ёмкости бота, затем слабый поток. Показывает, как очередь отказывает лишним («перегрузка»)
 * и как быстро бот возвращается к нормальному времени ответа после пика.
 */
class StressSimulation : BotSimulation("stress") {
    private val stress = properties.scenarios.stress

    override fun phases() = listOf(
        phase(Duration.ZERO, stress.duration, stress.rate, "вопр/с"),
        phase(
            stress.duration,
            stress.recoveryDuration,
            stress.recoveryRate,
            "вопр/с",
            "восстановление ${label(stress.recoveryRate, "вопр/с")}",
        ),
    )

    override fun parameters() = mapOf(
        "Стресс" to "${label(stress.rate, "вопр/с")} × ${text(stress.duration)}",
        "Восстановление" to "${label(stress.recoveryRate, "вопр/с")} × ${text(stress.recoveryDuration)}",
    )

    init {
        val picker = QuestionPicker(run.questions.pool, repeatShare = 0.0, hotCount = 0, seed = properties.questions.seed)
        setUp(
            scenario("Стресс").exec(singleQuestion(picker)).injectOpen(
                constantUsersPerSec(stress.rate).during(stress.duration),
                constantUsersPerSec(stress.recoveryRate).during(stress.recoveryDuration),
            ),
        ).protocols(protocol)
    }
}
