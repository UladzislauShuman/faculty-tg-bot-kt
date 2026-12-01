package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.CoreDsl.constantConcurrentUsers
import io.gatling.javaapi.core.CoreDsl.exec
import io.gatling.javaapi.core.CoreDsl.feed
import io.gatling.javaapi.core.CoreDsl.foreach
import io.gatling.javaapi.core.CoreDsl.scenario
import shuman.bsu.famcs.loadtest.question.service.DialogPicker
import shuman.bsu.famcs.loadtest.request.AskChain
import java.time.Duration

/**
 * Диалоги: N пользователей одновременно, каждый задаёт цепочку из 3–5 связанных вопросов сценария набора.
 * Со второго шага работает переписчик (лишний вызов модели) и растёт история в промпте — видно, во что это обходится.
 */
class DialogSimulation : BotSimulation("dialogs") {
    private val dialogs = properties.scenarios.dialogs

    override fun phases() = listOf(
        phase(Duration.ZERO, dialogs.duration, dialogs.users.toDouble(), "диалогов", "${dialogs.users} диалогов"),
    )

    override fun parameters() = mapOf(
        "Одновременных диалогов" to dialogs.users.toString(),
        "Шагов в диалоге" to "${dialogs.minSteps}–${dialogs.maxSteps}",
        "Длительность" to text(dialogs.duration),
    )

    init {
        val picker = DialogPicker(run.questions.dialogs, dialogs.minSteps, dialogs.maxSteps, properties.questions.seed)
        val dialog = feed(
            generateSequence {
                mapOf<String, Any>(
                    "userId" to run.nextUserId(),
                    "steps" to picker.next(),
                    "kind" to dialogKind,
                )
            }.iterator(),
        ).foreach({ session -> session.getList<String>("steps") }, "question", "stepIndex").on(
            exec { session -> session.set("step", session.getInt("stepIndex") + 1) }
                .exec(AskChain(run).build("шаг диалога")),
        )
        setUp(
            scenario("Диалоги").exec(dialog).injectClosed(constantConcurrentUsers(dialogs.users).during(dialogs.duration)),
        ).protocols(protocol)
    }
}
