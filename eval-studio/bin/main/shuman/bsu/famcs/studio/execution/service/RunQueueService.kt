package shuman.bsu.famcs.studio.execution.service

import shuman.bsu.famcs.studio.catalog.service.ParameterCatalog
import shuman.bsu.famcs.studio.catalog.service.QaSetCatalog
import shuman.bsu.famcs.studio.cost.model.RunEstimate
import shuman.bsu.famcs.studio.cost.service.RunEstimator
import shuman.bsu.famcs.studio.run.model.RunCost
import shuman.bsu.famcs.studio.run.model.RunManifest
import shuman.bsu.famcs.studio.run.model.RunSettings
import shuman.bsu.famcs.studio.run.model.RunStatus
import shuman.bsu.famcs.studio.run.model.StageKind
import shuman.bsu.famcs.studio.run.model.StageState
import shuman.bsu.famcs.studio.run.model.StageStatus
import shuman.bsu.famcs.studio.run.repository.RunRepository
import java.time.Clock

/**
 * Постановка прогонов в очередь и оценка до запуска. Очередь — это прогоны со статусом QUEUED в `runs/`: она переживает
 * перезапуск студии без отдельного файла.
 *
 * @property runs хранилище.
 * @property catalog параметры бота (снимок настроек).
 * @property estimator оценка стоимости и времени.
 * @property clock часы.
 * @property qaSets наборы вопросов (число вопросов для оценки).
 */
class RunQueueService(
    private val runs: RunRepository,
    private val catalog: ParameterCatalog,
    private val estimator: RunEstimator,
    private val clock: Clock,
    private val qaSets: QaSetCatalog,
) {
    /**
     * Оценка прогона без постановки.
     *
     * @param settings настройки из конструктора.
     */
    fun estimate(settings: RunSettings): RunEstimate =
        estimator.estimate(settings, snapshot(settings), runs.findAll(), qaSets.info(settings.qaSet).questions)

    /**
     * Ставит прогоны в очередь в заданном порядке.
     *
     * @param batch настройки прогонов.
     * @return созданные прогоны.
     */
    fun enqueue(batch: List<RunSettings>): List<RunManifest> {
        val history = runs.findAll()
        return batch.mapIndexed { index, settings ->
            require(settings.label.isNotBlank()) { "Метка прогона ${index + 1} пустая" }
            val snapshot = snapshot(settings)
            val estimate = estimator.estimate(settings, snapshot, history, qaSets.info(settings.qaSet).questions)
            val stages = StageKind.entries.map { kind ->
                val skipped = kind == StageKind.JUDGE && !settings.judge
                StageState(kind, if (skipped) StageStatus.SKIPPED else StageStatus.PENDING, expectedSec = estimate.stageSeconds[kind.name])
            }
            // Время создания сдвигается на номер в пакете: порядок очереди — порядок в конструкторе.
            val run = RunManifest(
                id = runs.newId(settings.label),
                createdAt = clock.instant().plusMillis(index.toLong()),
                status = RunStatus.QUEUED,
                settings = settings,
                snapshot = snapshot,
                stages = stages,
                cost = RunCost(estimatedUsd = estimate.usd, estimateNote = estimate.notes.joinToString("; ")),
            )
            runs.save(run)
            run
        }
    }

    /** Итоговые настройки бота для прогона: файлы бота, модели прогона, переопределения. */
    private fun snapshot(settings: RunSettings) = catalog.snapshot(settings.profile, settings.overrides, RunEnvironment.asBotSees(settings))
}
