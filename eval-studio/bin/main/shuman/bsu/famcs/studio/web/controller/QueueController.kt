package shuman.bsu.famcs.studio.web.controller

import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import shuman.bsu.famcs.studio.catalog.model.ParameterInfo
import shuman.bsu.famcs.studio.catalog.model.QaSetInfo
import shuman.bsu.famcs.studio.catalog.service.ParameterCatalog
import shuman.bsu.famcs.studio.catalog.service.QaSetCatalog
import shuman.bsu.famcs.studio.configuration.properties.StudioProperties
import shuman.bsu.famcs.studio.cost.model.RunEstimate
import shuman.bsu.famcs.studio.execution.service.RunExecutor
import shuman.bsu.famcs.studio.execution.service.RunQueueService
import shuman.bsu.famcs.studio.metric.model.MetricDefinition
import shuman.bsu.famcs.studio.metric.service.MetricRegistry
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.web.dto.StudioDefaults

/**
 * Конструктор прогонов: значения по умолчанию, каталог параметров бота, реестр метрик, оценка и постановка очереди.
 *
 * @property queue постановка в очередь и оценка.
 * @property catalog параметры бота.
 * @property registry реестр метрик.
 * @property executor исполнитель (какой прогон идёт).
 * @property properties настройки студии.
 * @property qaSets наборы вопросов.
 */
@RestController
@RequestMapping("/api")
class QueueController(
    private val queue: RunQueueService,
    private val catalog: ParameterCatalog,
    private val registry: MetricRegistry,
    private val executor: RunExecutor,
    private val properties: StudioProperties,
    private val qaSets: QaSetCatalog,
) {
    /** Значения по умолчанию, модели для выбора, цены, идущий прогон. */
    @GetMapping("/defaults")
    fun defaults() = StudioDefaults(properties.defaults, properties.prices, executor.current)

    /** Параметры бота с подписями для конструктора. */
    @GetMapping("/parameters")
    fun parameters(
        @RequestParam(defaultValue = "qwen") profile: String,
    ): List<ParameterInfo> = catalog.parameters(profile)

    /** Наборы вопросов бота с числом вопросов. */
    @GetMapping("/qa-sets")
    fun qaSets(): List<QaSetInfo> = qaSets.all()

    /** Описание метрик: названия и пояснения. */
    @GetMapping("/metrics")
    fun metrics(): List<MetricDefinition> = registry.definitions

    /** Оценка стоимости и времени прогона без запуска. */
    @PostMapping("/estimate")
    fun estimate(
        @RequestBody settings: RunSettings,
    ): RunEstimate = queue.estimate(settings)

    /** Ставит прогоны в очередь в заданном порядке. */
    @PostMapping("/queue")
    fun enqueue(
        @RequestBody batch: List<RunSettings>,
    ): List<RunManifest> = queue.enqueue(batch)
}
