package shuman.bsu.famcs.studio.run.model

import java.time.Instant

/**
 * Всё о прогоне, кроме тяжёлых данных: содержимое `run.json`.
 *
 * @property id имя папки прогона (`2026-10-26_1530_метка`).
 * @property createdAt когда поставлен в очередь (или когда был прогон, у импортированных).
 * @property status состояние.
 * @property settings что задал человек.
 * @property snapshot итоговые настройки бота на момент прогона: ключ `application.yaml` → значение. По нему фильтр и сравнение.
 * @property stages этапы с временем и прогрессом.
 * @property metrics метрики: идентификатор из реестра `metrics.yaml` → значение.
 * @property questions число вопросов в итоге.
 * @property cost токены и стоимость.
 * @property imported прогон перенесён из старой папки `out/`: снимка настроек и этапов нет.
 * @property source откуда импортирован (папка в `out/`).
 */
data class RunManifest(
    val id: String,
    val createdAt: Instant,
    val status: RunStatus,
    val settings: RunSettings,
    val snapshot: Map<String, String> = emptyMap(),
    val stages: List<StageState> = emptyList(),
    val metrics: Map<String, Double?> = emptyMap(),
    val questions: Int = 0,
    val cost: RunCost = RunCost(),
    val imported: Boolean = false,
    val source: String? = null,
) {
    /** Начало первого этапа. */
    val startedAt: Instant? get() = stages.mapNotNull { it.startedAt }.minOrNull()

    /** Конец последнего этапа. */
    val finishedAt: Instant? get() = if (status == RunStatus.RUNNING ||
        status == RunStatus.QUEUED
    ) {
        null
    } else {
        stages.mapNotNull { it.finishedAt }.maxOrNull()
    }
}
