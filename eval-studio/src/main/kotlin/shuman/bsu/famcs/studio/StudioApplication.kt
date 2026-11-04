package shuman.bsu.famcs.studio

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

/** Студия прогонов качества: локальный веб-интерфейс для запуска, просмотра и сравнения прогонов бота (ADR-011). */
@SpringBootApplication
@ConfigurationPropertiesScan
class StudioApplication

/** Точка входа: `./gradlew bootRun`, затем http://localhost:8090. */
fun main(args: Array<String>) {
    runApplication<StudioApplication>(*args)
}
