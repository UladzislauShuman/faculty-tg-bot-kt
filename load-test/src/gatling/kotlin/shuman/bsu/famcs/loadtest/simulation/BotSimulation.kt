package shuman.bsu.famcs.loadtest.simulation

import io.gatling.javaapi.core.ChainBuilder
import io.gatling.javaapi.core.CoreDsl.feed
import io.gatling.javaapi.core.Simulation
import io.gatling.javaapi.http.HttpDsl.http
import io.gatling.javaapi.http.HttpProtocolBuilder
import shuman.bsu.famcs.loadtest.configuration.LoadTestConfigLoader
import shuman.bsu.famcs.loadtest.configuration.properties.LoadTestProperties
import shuman.bsu.famcs.loadtest.question.model.QuestionKind
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import shuman.bsu.famcs.loadtest.request.AskChain
import shuman.bsu.famcs.loadtest.run.model.Phase
import shuman.bsu.famcs.loadtest.run.service.LoadRun
import java.nio.file.Path
import java.time.Duration
import java.util.Locale

/**
 * Общее для всех сценариев: параметры из `load-test.yaml`, прогон ([LoadRun]), протокол HTTP и цепочка «один вопрос».
 * Сценарий-наследник описывает только отрезки нагрузки и профиль впрыска пользователей.
 *
 * @param simulationName имя сценария для папки прогона.
 */
abstract class BotSimulation(
    private val simulationName: String,
) : Simulation() {
    /** Параметры прогона с переопределениями `-Pload.…`. */
    protected val properties: LoadTestProperties = LoadTestConfigLoader().load(
        Path.of(requireNotNull(System.getProperty("load.config")) { "Нет свойства load.config: запускайте через Gradle (gatlingRun)" }),
        System.getProperties().stringPropertyNames().associateWith { System.getProperty(it) },
    )

    /** Прогон создаётся при первом обращении: отрезки наследника к этому моменту уже известны. */
    protected val run: LoadRun by lazy {
        LoadRun(simulationName, properties, Path.of(System.getProperty("load.project-dir")), phases(), parameters())
    }

    /** Протокол HTTP: адрес бота. */
    protected val protocol: HttpProtocolBuilder = http.baseUrl(properties.target.baseUrl).acceptHeader("application/json")

    /** Отрезки нагрузки для сводки. */
    protected abstract fun phases(): List<Phase>

    /** Параметры сценария для шапки сводки. */
    protected abstract fun parameters(): Map<String, String>

    /**
     * Цепочка «новый пользователь задаёт один вопрос из [picker]».
     *
     * @param picker откуда брать вопросы.
     */
    protected fun singleQuestion(picker: QuestionPicker): ChainBuilder = feed(
        generateSequence {
            val question = picker.next()
            mapOf<String, Any>("userId" to run.nextUserId(), "question" to question.text, "kind" to question.kind.name)
        }.iterator(),
    ).exec(AskChain(run).build("вопрос"))

    /** Подпись ступени: «4 польз.», «0,5 вопр/с». */
    protected fun label(
        value: Double,
        unit: String,
    ): String = "${String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.').replace('.', ',')} $unit"

    /** Длительность для сводки: «3 мин», «1 мин 30 с», «0 с». */
    protected fun text(duration: Duration): String = listOfNotNull(
        duration.toMinutes().takeIf { it > 0 }?.let { "$it мин" },
        duration.toSecondsPart().takeIf { it > 0 || duration.toMinutes() == 0L }?.let { "$it с" },
    ).joinToString(" ")

    /** Отрезок от [start] длиной [duration]. */
    protected fun phase(
        start: Duration,
        duration: Duration,
        load: Double,
        unit: String,
        name: String = label(load, unit),
    ) = Phase(name, start, duration, load, unit)

    override fun before() = run.start()

    override fun after() = run.finish()

    /** Тип вопроса для шагов диалога. */
    protected val dialogKind: String = QuestionKind.DIALOG.name
}
