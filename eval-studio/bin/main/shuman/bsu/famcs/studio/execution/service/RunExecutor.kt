package shuman.bsu.famcs.studio.execution.service

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import shuman.bsu.famcs.studio.catalog.service.EnvironmentNames
import shuman.bsu.famcs.studio.execution.model.ProcessResult
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.model.StageKind
import shuman.bsu.famcs.studio.run.model.StageState
import shuman.bsu.famcs.studio.run.model.StageStatus
import shuman.bsu.famcs.studio.run.repository.RunRepository
import shuman.bsu.famcs.studio.run.service.RunSummarizer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.toKotlinDuration

private val log = KotlinLogging.logger {}

/**
 * Исполнитель очереди: берёт самый ранний прогон в очереди и проводит его по этапам, строго по одному прогону.
 *
 * Этапы записаны явно и линейно ([execute]): проверка моделей → запуск бота → сбор ответов → судья → сводка. Каждый этап —
 * команда скрипта или Gradle бота; журнал этапа — `heavy/<этап>.log`, прогресс — из `heavy/events.jsonl`.
 * Состояние пишется в `run.json` после каждого изменения: интерфейс читает его и показывает этапы.
 *
 * @property runs хранилище.
 * @property runner запуск команд.
 * @property summarizer итог прогона.
 * @property progress чтение прогресса проверок.
 * @property ragDir папка проекта бота.
 * @property pollInterval как часто читать прогресс.
 * @property clock часы.
 */
class RunExecutor(
    private val runs: RunRepository,
    private val runner: ProcessRunner,
    private val summarizer: RunSummarizer,
    private val progress: ProgressReader,
    private val ragDir: Path,
    private val pollInterval: java.time.Duration,
    private val clock: Clock,
) {
    private val running = AtomicReference<String?>(null)
    private val cancelRequested = AtomicReference<String?>(null)

    /** Идентификатор прогона, который идёт сейчас. */
    val current: String? get() = running.get()

    /**
     * Запускает цикл очереди в фоне. Прогон, оставшийся «идущим» после прошлого запуска студии, помечается сбоем.
     *
     * @param scope область жизни приложения.
     */
    fun start(scope: CoroutineScope): Job {
        runs.findAll().filter { it.status == RunStatus.RUNNING }.forEach { stale ->
            runs.update(stale.id) { finish(it, RunStatus.FAILED, "Студия перезапущена во время прогона") }
        }
        return scope.launch {
            while (isActive) {
                val next = runs.findAll().filter { it.status == RunStatus.QUEUED }.minByOrNull { it.createdAt }
                if (next == null) {
                    delay(IDLE)
                } else {
                    running.set(next.id)
                    try {
                        execute(next)
                    } catch (e: Exception) {
                        log.error(e) { "Прогон ${next.id} упал" }
                        runs.update(next.id) { finish(it, RunStatus.FAILED, "Внутренняя ошибка студии: ${e.message}") }
                    } finally {
                        running.set(null)
                        cancelRequested.set(null)
                    }
                }
            }
        }
    }

    /**
     * Останавливает прогон: идущий — вместе с текущей командой, ожидающий — убирает из очереди.
     *
     * @param id прогон.
     */
    fun cancel(id: String) {
        if (running.get() == id) {
            cancelRequested.set(id)
            runner.cancelCurrent()
        } else {
            runs.update(id) { if (it.status == RunStatus.QUEUED) finish(it, RunStatus.CANCELLED, "Убран из очереди") else it }
        }
    }

    /** Проводит прогон по этапам. Первый неудачный этап останавливает прогон. */
    private suspend fun execute(run: RunManifest) {
        val id = run.id
        val heavy = runs.heavyDir(id)
        Files.createDirectories(heavy)
        val env = RunEnvironment.of(run.settings)
        val events = heavy.resolve("events.jsonl")
        runs.update(id) { it.copy(status = RunStatus.RUNNING) }
        log.info { "Прогон $id: начало" }

        val models = run.settings.models
        if (!stage(id, StageKind.PROBE) {
                val result = runner.run(
                    listOf("bash", "scripts/probe-models.sh", models.answer, models.fast, models.judge),
                    ragDir,
                    env,
                    heavy.resolve("probe.log"),
                )
                // Таблица проверки: строка на модель; модель жива, если в строке «живая».
                val dead = result.output.drop(1).filter { it.isNotBlank() && "живая" !in it }
                if (result.exitCode == 0 &&
                    dead.isNotEmpty()
                ) {
                    result.copy(exitCode = 1, output = listOf("Модель не отвечает:") + dead)
                } else {
                    result
                }
            }
        ) {
            return
        }
        if (!stage(id, StageKind.STACK) {
                val override = writeComposeOverride(heavy, run.settings.overrides)
                runner.run(listOf("bash", "scripts/eval-stack-up.sh", override.toString()), ragDir, env, heavy.resolve("stack.log"))
            }
        ) {
            return
        }
        val collect = listOf(
            "bash",
            "scripts/eval-env.sh",
            "./gradlew",
            "evalTest",
            "--tests",
            "*EndToEndCollectEvalTest",
            "-Peval.parallelism=${run.settings.parallelism}",
            "-Peval.runDir=${runs.dir(id).toAbsolutePath()}",
            "-Peval.events=$events",
            "-Peval.qaSet=${run.settings.qaSet}",
        )
        if (!stage(id, StageKind.COLLECT, events) { runner.run(collect, ragDir, env, heavy.resolve("collect.log")) }) return
        if (run.settings.judge) {
            val judge = listOf(
                "bash",
                "scripts/eval-env.sh",
                "./gradlew",
                "evalTest",
                "--tests",
                "*EndToEndJudgeEvalTest",
                "-Peval.profile=${run.settings.profile}",
                "-Peval.parallelism=${run.settings.parallelism}",
                "-Peval.answers=${heavy.resolve("answers.jsonl")}",
                "-Peval.judgeDir=$heavy",
                "-Peval.events=$events",
                "-Peval.qaSet=${run.settings.qaSet}",
            )
            if (!stage(id, StageKind.JUDGE, events) { runner.run(judge, ragDir, env, heavy.resolve("judge.log")) }) return
        }
        if (!stage(id, StageKind.SUMMARY) {
                summarizer.summarize(id)
                ProcessResult(0, emptyList())
            }
        ) {
            return
        }
        runs.update(id) { it.copy(status = RunStatus.FINISHED) }
        log.info { "Прогон $id: готово" }
    }

    /**
     * Один этап: отметки начала и конца, прогресс из файла событий, итог в `run.json`.
     *
     * @param id прогон.
     * @param kind этап.
     * @param events файл событий проверок, если этап пишет прогресс.
     * @param work работа этапа.
     * @return `true`, если этап прошёл и можно идти дальше.
     */
    private suspend fun stage(
        id: String,
        kind: StageKind,
        events: Path? = null,
        work: suspend () -> ProcessResult,
    ): Boolean {
        updateStage(id, kind) { it.copy(status = StageStatus.RUNNING, startedAt = clock.instant(), log = "${kind.name.lowercase()}.log") }
        val result = coroutineScope {
            val watcher = events?.let { file -> launch { watchProgress(id, kind, file) } }
            try {
                work()
            } finally {
                watcher?.cancel()
            }
        }
        events?.let { readProgress(id, kind, it) }
        val cancelled = result.cancelled || cancelRequested.get() == id
        return when {
            cancelled -> {
                runs.update(id) { run ->
                    finish(
                        run.withStage(kind) {
                            it.copy(status = StageStatus.FAILED, finishedAt = clock.instant(), message = "Остановлен")
                        },
                        RunStatus.CANCELLED,
                        "Остановлен человеком",
                    )
                }
                false
            }

            result.exitCode != 0 -> {
                val reason = result.output.takeLast(FAILURE_LINES).joinToString("\n")
                runs.update(id) { run ->
                    finish(
                        run.withStage(kind) { it.copy(status = StageStatus.FAILED, finishedAt = clock.instant(), message = reason) },
                        RunStatus.FAILED,
                        null,
                    )
                }
                log.warn { "Прогон $id: этап ${kind.title} не прошёл (код ${result.exitCode})" }
                false
            }

            else -> {
                updateStage(id, kind) { it.copy(status = StageStatus.DONE, finishedAt = clock.instant(), remainingSec = 0) }
                true
            }
        }
    }

    /** Пока этап идёт, раз в [pollInterval] переносит прогресс проверки в `run.json`. */
    private suspend fun watchProgress(
        id: String,
        kind: StageKind,
        events: Path,
    ) {
        while (true) {
            delay(pollInterval.toKotlinDuration())
            readProgress(id, kind, events)
        }
    }

    /** Переносит последнее событие этапа в `run.json`. */
    private fun readProgress(
        id: String,
        kind: StageKind,
        events: Path,
    ) {
        val name = kind.progressStage ?: return
        val last = progress.last(events, name) ?: return
        updateStage(id, kind) {
            it.copy(
                done = last.done,
                total = last.total,
                remainingSec = last.remainingSec,
                message =
                    last.note ?: it.message,
            )
        }
    }

    /** Меняет один этап прогона. */
    private fun updateStage(
        id: String,
        kind: StageKind,
        change: (StageState) -> StageState,
    ) {
        runs.update(id) { it.withStage(kind, change) }
    }

    /** Прогон с изменённым этапом. */
    private fun RunManifest.withStage(
        kind: StageKind,
        change: (StageState) -> StageState,
    ) = copy(stages = stages.map { if (it.kind == kind) change(it) else it })

    /** Завершает прогон: статус, причина у первого незавершённого этапа, остальные — пропущены. */
    private fun finish(
        run: RunManifest,
        status: RunStatus,
        reason: String?,
    ): RunManifest = run.copy(
        status = status,
        stages = run.stages.map {
            when (it.status) {
                StageStatus.PENDING -> it.copy(status = StageStatus.SKIPPED)
                StageStatus.RUNNING -> it.copy(status = StageStatus.FAILED, finishedAt = clock.instant(), message = reason ?: it.message)
                else -> it
            }
        },
    )

    /**
     * Файл наложения Docker Compose с переопределениями настроек бота: ключи `application.yaml` становятся переменными окружения
     * контейнера бота. Отдельный файл на прогон: настройки прогона не попадают в общий `docker-compose.yml`.
     */
    private fun writeComposeOverride(
        heavy: Path,
        overrides: Map<String, String>,
    ): Path {
        val file = heavy.resolve("compose-override.yml")
        val lines = buildString {
            appendLine("services:")
            appendLine("  bot:")
            appendLine("    environment:")
            if (overrides.isEmpty()) appendLine("      STUDIO_RUN: \"true\"")
            overrides.forEach { (key, value) -> appendLine("      ${EnvironmentNames.of(key)}: \"${value.replace("\"", "\\\"")}\"") }
        }
        Files.writeString(file, lines)
        return file
    }

    private companion object {
        val IDLE = kotlin.time.Duration.parse("3s")
        const val FAILURE_LINES = 15
    }
}
