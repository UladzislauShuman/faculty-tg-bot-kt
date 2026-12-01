package shuman.bsu.famcs.studio.execution

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import shuman.bsu.famcs.studio.configuration.properties.StudioProperties
import shuman.bsu.famcs.studio.cost.service.RunEstimator
import shuman.bsu.famcs.studio.execution.model.ProcessResult
import shuman.bsu.famcs.studio.execution.service.ProcessRunner
import shuman.bsu.famcs.studio.execution.service.ProgressReader
import shuman.bsu.famcs.studio.execution.service.RunExecutor
import shuman.bsu.famcs.studio.metric.service.MetricsCalculator
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunModels
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.model.StageKind
import shuman.bsu.famcs.studio.run.model.StageState
import shuman.bsu.famcs.studio.run.model.StageStatus
import shuman.bsu.famcs.studio.run.repository.file.RunRepositoryFileImpl
import shuman.bsu.famcs.studio.run.service.RunSummarizer
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RunExecutorTest {
    @TempDir
    lateinit var root: Path

    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun stop() = scope.cancel()

    /** Фейковые команды: сбор пишет ответы и прогресс, судья — оценки; этап из [failOn] падает. */
    private class FakeRunner(
        private val runDir: () -> Path,
        private val failOn: String? = null,
    ) : ProcessRunner {
        val commands = CopyOnWriteArrayList<List<String>>()

        override suspend fun run(
            command: List<String>,
            workDir: Path,
            environment: Map<String, String>,
            log: Path,
        ): ProcessResult {
            commands += command
            val text = command.joinToString(" ")
            if (failOn != null && failOn in text) return ProcessResult(1, listOf("Модель не отвечает"))
            val heavy = runDir().resolve("heavy")
            Files.createDirectories(heavy)
            if ("EndToEndCollectEvalTest" in text) {
                Files.writeString(
                    heavy.resolve("answers.jsonl"),
                    """{"id":1,"status":"ANSWERED","model":"m","tokensIn":100,"tokensOut":5,"elapsedMs":2000}""" + "\n",
                )
                Files.writeString(
                    heavy.resolve("events.jsonl"),
                    """{"stage":"Сбор ответов","done":1,"total":1,"elapsedSec":2,"remainingSec":0}""" + "\n",
                )
            }
            if ("EndToEndJudgeEvalTest" in text) {
                Files.writeString(
                    heavy.resolve("e2e_judged.jsonl"),
                    JUDGED + "\n",
                )
            }
            return ProcessResult(0, listOf("Модель HTTP Результат", "m 200 живая: «ok»"))
        }

        override fun cancelCurrent() = Unit

        private companion object {
            const val JUDGED = "{\"id\":1,\"scenario\":null,\"step\":0,\"question\":\"q\",\"status\":\"ANSWERED\",\"correct\":\"PASS\"," +
                "\"grade\":\"CORRECT\",\"factsShare\":\"1,00\",\"factsMissing\":[],\"needsReview\":false,\"faithful\":\"PASS\"," +
                "\"relevant\":\"PASS\",\"found\":\"1,00\",\"pageHit\":true}"
        }
    }

    private fun executor(runner: ProcessRunner): Pair<RunExecutor, RunRepositoryFileImpl> {
        val runs = RunRepositoryFileImpl(root, mapper, Clock.systemUTC())
        val estimator = RunEstimator(StudioProperties.Estimates(1, 1, 1, 1, 1, 10), emptyMap())
        val summarizer = RunSummarizer(runs, MetricsCalculator(), estimator, mapper)
        return RunExecutor(runs, runner, summarizer, ProgressReader(mapper), root, Duration.ofMillis(50), Clock.systemUTC()) to runs
    }

    private fun queued(id: String) = RunManifest(
        id = id,
        createdAt = Instant.now(),
        status = RunStatus.QUEUED,
        settings = RunSettings("метка", models = RunModels("m", "f", "j")),
        stages = StageKind.entries.map { StageState(it) },
    )

    /** Ждёт, пока прогон не уйдёт из очереди и выполнения. */
    private fun awaitDone(
        runs: RunRepositoryFileImpl,
        id: String,
    ): RunManifest {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val run = runs.find(id)!!
            if (run.status != RunStatus.QUEUED && run.status != RunStatus.RUNNING) return run
            Thread.sleep(50)
        }
        error("Прогон $id не закончился")
    }

    @Test
    fun `прогон проходит все этапы по порядку и получает метрики`() {
        lateinit var runs: RunRepositoryFileImpl
        val runner = FakeRunner({ runs.dir("r1") })
        val (executor, repo) = executor(runner)
        runs = repo
        repo.save(queued("r1"))

        executor.start(scope)
        val done = awaitDone(repo, "r1")

        assertEquals(RunStatus.FINISHED, done.status)
        assertTrue(done.stages.all { it.status == StageStatus.DONE }, done.stages.toString())
        assertEquals(1.0, done.metrics["correct"])
        assertEquals(1, done.stages.first { it.kind == StageKind.COLLECT }.done)
        val order = runner.commands.map { c -> c.first { it.endsWith(".sh") || it.startsWith("*") }.substringAfterLast('/') }
        assertEquals(listOf("probe-models.sh", "eval-stack-up.sh", "eval-env.sh", "eval-env.sh"), order)
    }

    @Test
    fun `сбой этапа останавливает прогон, остальные этапы пропущены`() {
        lateinit var runs: RunRepositoryFileImpl
        val (executor, repo) = executor(FakeRunner({ runs.dir("r2") }, failOn = "probe-models"))
        runs = repo
        repo.save(queued("r2"))

        executor.start(scope)
        val done = awaitDone(repo, "r2")

        assertEquals(RunStatus.FAILED, done.status)
        assertEquals(StageStatus.FAILED, done.stages.first().status)
        assertTrue(
            "Модель не отвечает" in done.stages
                .first()
                .message
                .orEmpty(),
        )
        assertTrue(done.stages.drop(1).all { it.status == StageStatus.SKIPPED })
    }
}
