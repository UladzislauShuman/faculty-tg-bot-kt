package shuman.bsu.famcs.loadtest.report

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import shuman.bsu.famcs.loadtest.report.service.PhasesCsvReader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Чтение `phases.csv`: подпись в кавычках с десятичной запятой не сдвигает столбцы. */
class PhasesCsvReaderTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `подпись с запятой в кавычках, пустой перцентиль - null`() {
        val file = dir.resolve("phases.csv")
        Files.writeString(
            file,
            "phase,load,unit,sent,throughput_per_min,p50_ms,p95_ms,p99_ms,answered_share,no_info_share,overloaded_share\n" +
                "\"восстановление 0,1 вопр/с\",0.1,вопр/с,20,13.0,8319,59106,59106,0.85,0.0,0.15\n" +
                "\"всплеск 20\",20.0,вопросов разом,20,0.0,,,,0.0,0.0,0.0\n",
        )

        val rows = PhasesCsvReader().read(file)

        assertEquals(0.1, rows[0].load)
        assertEquals(59_106, rows[0].p95Ms)
        assertEquals(0.15, rows[0].overloadedShare)
        assertNull(rows[1].p50Ms)
    }
}
