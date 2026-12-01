package shuman.bsu.famcs.loadtest.configuration

import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.time.Duration
import kotlin.test.assertEquals

/** Конфиг нагрузочного теста: настоящий `load-test.yaml` читается целиком, переопределения `load.…` применяются. */
class LoadTestConfigLoaderTest {
    private val file = Path.of("load-test.yaml")

    @Test
    fun `рабочий load-test yaml читается, длительности в записи 5m и 200s`() {
        val properties = LoadTestConfigLoader().load(file)

        assertEquals(listOf(1, 2, 4, 8, 10, 16, 20), properties.scenarios.stairs.levels)
        assertEquals(Duration.ofSeconds(200), properties.target.requestTimeout)
        assertEquals(Duration.ofMinutes(10), properties.scenarios.constant.duration)
    }

    @Test
    fun `переопределения меняют число, длительность и список, служебные свойства пропускаются`() {
        val properties = LoadTestConfigLoader().load(
            file,
            mapOf(
                "load.scenarios.repeats.repeat-share" to "0.5",
                "load.scenarios.stairs.level-duration" to "30s",
                "load.scenarios.stairs.levels" to "1,2",
                "load.config" to "/где-то/load-test.yaml",
                "user.home" to "/Users/x",
            ),
        )

        assertEquals(0.5, properties.scenarios.repeats.repeatShare)
        assertEquals(Duration.ofSeconds(30), properties.scenarios.stairs.levelDuration)
        assertEquals(listOf(1, 2), properties.scenarios.stairs.levels)
    }
}
