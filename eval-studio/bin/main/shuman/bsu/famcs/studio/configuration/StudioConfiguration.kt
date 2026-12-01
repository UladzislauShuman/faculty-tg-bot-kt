package shuman.bsu.famcs.studio.configuration

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import shuman.bsu.famcs.studio.catalog.service.ParameterCatalog
import shuman.bsu.famcs.studio.catalog.service.QaSetCatalog
import shuman.bsu.famcs.studio.catalog.service.YamlCommentParser
import shuman.bsu.famcs.studio.configuration.properties.StudioProperties
import shuman.bsu.famcs.studio.cost.service.RunEstimator
import shuman.bsu.famcs.studio.execution.service.ProcessRunner
import shuman.bsu.famcs.studio.execution.service.ProgressReader
import shuman.bsu.famcs.studio.execution.service.RunExecutor
import shuman.bsu.famcs.studio.execution.service.RunQueueService
import shuman.bsu.famcs.studio.execution.service.implementation.ProcessRunnerImpl
import shuman.bsu.famcs.studio.legacy.LegacyRunImporter
import shuman.bsu.famcs.studio.metric.service.MetricRegistry
import shuman.bsu.famcs.studio.metric.service.MetricsCalculator
import shuman.bsu.famcs.studio.run.repository.RunRepository
import shuman.bsu.famcs.studio.run.repository.file.RunRepositoryFileImpl
import shuman.bsu.famcs.studio.run.service.RunSummarizer
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * Сборка студии: хранилище прогонов в папке, каталог параметров бота, оценка, исполнитель очереди.
 * При старте переносит старые прогоны из `out/` и запускает исполнитель.
 */
@Configuration(proxyBeanMethods = false)
class StudioConfiguration {
    /** Область жизни фоновой работы (исполнитель очереди); останавливается вместе с приложением. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Часы приложения. */
    @Bean
    fun clock(): Clock = Clock.systemDefaultZone()

    /** Прогоны в папке `runs/`. */
    @Bean
    fun runRepository(
        properties: StudioProperties,
        mapper: JsonMapper,
        clock: Clock,
    ): RunRepository = RunRepositoryFileImpl(properties.runsPath, mapper, clock)

    /** Реестр метрик из ресурса `metrics.yaml`. */
    @Bean
    fun metricRegistry(): MetricRegistry = MetricRegistry.fromYaml(resource("/metrics.yaml"))

    /** Подсчёт метрик по файлам прогона. */
    @Bean
    fun metricsCalculator() = MetricsCalculator()

    /** Оценка стоимости и времени. */
    @Bean
    fun runEstimator(properties: StudioProperties) = RunEstimator(properties.estimates, properties.prices)

    /** Итог прогона. */
    @Bean
    fun runSummarizer(
        runs: RunRepository,
        calculator: MetricsCalculator,
        estimator: RunEstimator,
        mapper: JsonMapper,
    ) = RunSummarizer(runs, calculator, estimator, mapper)

    /** Параметры бота из его `application.yaml`. */
    @Bean
    fun parameterCatalog(properties: StudioProperties) =
        ParameterCatalog(properties.ragPath.resolve("src/main/resources"), YamlCommentParser())

    /** Постановка в очередь. */
    @Bean
    fun runQueueService(
        runs: RunRepository,
        catalog: ParameterCatalog,
        estimator: RunEstimator,
        clock: Clock,
        qaSets: QaSetCatalog,
    ) = RunQueueService(runs, catalog, estimator, clock, qaSets)

    /** Наборы вопросов бота. */
    @Bean
    fun qaSetCatalog(properties: StudioProperties) = QaSetCatalog(properties.ragPath)

    /** Запуск команд бота. */
    @Bean
    fun processRunner(): ProcessRunner = ProcessRunnerImpl()

    /** Исполнитель очереди. */
    @Bean
    fun runExecutor(
        runs: RunRepository,
        runner: ProcessRunner,
        summarizer: RunSummarizer,
        mapper: JsonMapper,
        properties: StudioProperties,
        clock: Clock,
    ) = RunExecutor(
        runs,
        runner,
        summarizer,
        ProgressReader(mapper),
        properties.ragPath,
        properties.pollInterval,
        clock,
    )

    /** Перенос старых прогонов из `out/`. */
    @Bean
    fun legacyRunImporter(
        properties: StudioProperties,
        runs: RunRepository,
        summarizer: RunSummarizer,
        mapper: JsonMapper,
        clock: Clock,
    ) = LegacyRunImporter(properties.legacyPath, runs, summarizer, mapper, clock.zone)

    /** После старта: перенос старых прогонов и запуск очереди. */
    @EventListener(ApplicationReadyEvent::class)
    fun onReady(event: ApplicationReadyEvent) {
        val context = event.applicationContext
        context.getBean(LegacyRunImporter::class.java).import(resource("/legacy-runs.yaml"))
        context.getBean(RunExecutor::class.java).start(scope)
    }

    /** Останавливает фоновую работу при остановке приложения. */
    @jakarta.annotation.PreDestroy
    fun stop() {
        scope.cancel()
    }

    /** Текст ресурса студии. */
    private fun resource(path: String): String =
        requireNotNull(StudioConfiguration::class.java.getResourceAsStream(path)) {
            "Нет ресурса $path"
        }.use { it.readBytes().toString(Charsets.UTF_8) }
}
