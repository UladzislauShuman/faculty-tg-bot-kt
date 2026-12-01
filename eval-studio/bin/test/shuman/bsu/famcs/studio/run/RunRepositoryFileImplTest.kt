package shuman.bsu.famcs.studio.run

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunModels
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.repository.file.RunRepositoryFileImpl
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RunRepositoryFileImplTest {
    @TempDir
    lateinit var root: Path

    private val mapper = JsonMapper.builder().addModule(kotlinModule()).build()
    private val clock = Clock.fixed(Instant.parse("2026-10-26T12:30:00Z"), ZoneOffset.UTC)

    private fun repository() = RunRepositoryFileImpl(root, mapper, clock)

    private fun run(id: String) = RunManifest(
        id,
        Instant.parse("2026-10-26T12:30:00Z"),
        RunStatus.QUEUED,
        RunSettings("метка", models = RunModels("a", "b", "c")),
    )

    @Test
    fun `прогон сохраняется и читается, изменение идёт под блокировкой`() {
        val repo = repository()
        repo.save(run("r1"))

        repo.update("r1") { it.copy(status = RunStatus.RUNNING) }

        assertEquals(RunStatus.RUNNING, repo.find("r1")?.status)
        assertEquals(listOf("r1"), repo.findAll().map { it.id })
    }

    @Test
    fun `идентификатор из даты, времени и метки, повтор получает номер`() {
        val repo = repository()
        val first = repo.newId("Top-N 5, Qwen!")
        repo.save(run(first))

        assertEquals("2026-10-26_1230_top_n_5_qwen", first)
        assertEquals("2026-10-26_1230_top_n_5_qwen_2", repo.newId("Top-N 5, Qwen!"))
    }

    @Test
    fun `выход за папку прогонов запрещён`() {
        assertFailsWith<IllegalArgumentException> { repository().dir("..") }
        assertFailsWith<IllegalArgumentException> { repository().dir("../etc") }
    }
}
