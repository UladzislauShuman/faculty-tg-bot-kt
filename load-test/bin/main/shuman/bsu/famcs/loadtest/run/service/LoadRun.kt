package shuman.bsu.famcs.loadtest.run.service

import shuman.bsu.famcs.loadtest.configuration.properties.LoadTestProperties
import shuman.bsu.famcs.loadtest.metrics.service.MetricsSampler
import shuman.bsu.famcs.loadtest.question.model.QuestionSet
import shuman.bsu.famcs.loadtest.question.service.QuestionSetLoader
import shuman.bsu.famcs.loadtest.record.model.RequestRecord
import shuman.bsu.famcs.loadtest.record.service.RequestRecorder
import shuman.bsu.famcs.loadtest.report.service.ChartWriter
import shuman.bsu.famcs.loadtest.report.service.PhaseStatsCalculator
import shuman.bsu.famcs.loadtest.report.service.SummaryWriter
import shuman.bsu.famcs.loadtest.run.model.Phase
import shuman.bsu.famcs.loadtest.run.model.StackInfo
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/**
 * Один прогон от разогрева до сводки. Сценарий Gatling видит только этот класс: выдать пользователя, записать итог запроса,
 * начать и закончить. Порядок: папка прогона → разогрев → сбор метрик и прогресс → нагрузка (Gatling) → сводка и графики.
 *
 * @param simulation имя сценария (папка прогона и заголовки).
 * @param properties параметры из `load-test.yaml`.
 * @param projectDir папка `load-test`: от неё считаются пути конфига.
 * @param phases отрезки нагрузки.
 * @param parameters параметры сценария для шапки сводки.
 * @param clock часы.
 */
class LoadRun(
    val simulation: String,
    val properties: LoadTestProperties,
    private val projectDir: Path,
    private val phases: List<Phase>,
    private val parameters: Map<String, String>,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Папка прогона: `<output.dir>/<время>-<сценарий>`. */
    val runDir: Path = projectDir
        .resolve(properties.output.dir)
        .resolve("${DIR_TIME.format(clock.instant())}-$simulation${labelSuffix()}")
        .normalize()
        .also { Files.createDirectories(it) }

    /** Ключ HTTP-входа бота из окружения. */
    val apiKey: String = requireNotNull(System.getenv(properties.target.apiKeyEnv)?.takeIf { it.isNotBlank() }) {
        "Нет ключа HTTP-входа в переменной ${properties.target.apiKeyEnv}: запускайте через scripts/run-load.sh"
    }

    /** Вопросы наборов из конфига. */
    val questions: QuestionSet = QuestionSetLoader().load(properties.questions.files.map { projectDir.resolve(it).normalize() })

    private val users = AtomicLong(clock.millis() * properties.users.idMultiplier)
    private val recorder = RequestRecorder(runDir.resolve("requests.csv"))
    private val sampler = MetricsSampler(properties.sampling, runDir.resolve("samples.csv"), clock)
    private val progress =
        ProgressReporter(simulation, phases.maxOf { it.end }, properties.sampling.progressInterval, recorder, sampler, clock)
    private var loadStartMs = 0L

    /** Новый Telegram ID для виртуального пользователя. */
    fun nextUserId(): Long = users.incrementAndGet()

    /** Записывает итог запроса. */
    fun record(record: RequestRecord) = recorder.record(record)

    /** Разогрев, затем запуск сбора метрик и печати прогресса. Нагрузка начинается сразу после. */
    fun start() {
        val client = BotClient(properties.target.baseUrl, apiKey, properties.target.requestTimeout)
        properties.warmup.questions.forEachIndexed { i, text ->
            val status = client.ask(nextUserId(), text)
            println("Разогрев ${i + 1} из ${properties.warmup.questions.size}: $status")
        }
        sampler.start()
        loadStartMs = clock.millis()
        progress.start()
        println("Нагрузка $simulation началась, данные прогона: $runDir")
    }

    /** Останавливает сбор, пишет сводку и графики, оставляет путь прогона для run-load.sh. */
    fun finish() {
        progress.close()
        sampler.close()
        recorder.close()
        val records = recorder.snapshot()
        val samples = sampler.snapshot()
        val stats = PhaseStatsCalculator().calculate(phases, loadStartMs, records, samples)
        SummaryWriter().write(runDir, simulation, loadStartMs, StackInfo.fromEnvironment(), parameters, stats)
        ChartWriter().write(runDir, "Нагрузочный тест: $simulation", stats, records, samples, loadStartMs, TARGET_P95_MS)
        Files.createDirectories(projectDir.resolve("build"))
        Files.writeString(projectDir.resolve("build/last-run.txt"), runDir.toString())
        println("Сводка: ${runDir.resolve("summary.md")}")
    }

    /** Подпись прогона улучшения (`LOAD_RUN_LABEL` от run-load.sh) в имени папки: «-cpu-threads-6»; у базового прогона пусто. */
    private fun labelSuffix(): String = System
        .getenv("LOAD_RUN_LABEL")
        .orEmpty()
        .replace(Regex("[^A-Za-z0-9._-]"), "-")
        .takeIf { it.isNotEmpty() }
        ?.let { "-$it" }
        .orEmpty()

    private companion object {
        /** Цель p95 из M-3 (10 одновременных вопросов): линия на графике времени ответа. */
        const val TARGET_P95_MS = 20_000L
        val DIR_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm").withZone(ZoneId.of("Europe/Minsk"))
    }
}
