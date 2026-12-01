package shuman.bsu.famcs.studio.run.model

import java.time.Instant

/**
 * Этап прогона: состояние, время и прогресс.
 *
 * @property kind какой этап.
 * @property status состояние.
 * @property startedAt начало.
 * @property finishedAt конец.
 * @property done сколько шагов сделано (вопросов, ответов); 0 у этапов без прогресса.
 * @property total сколько шагов всего.
 * @property expectedSec ожидаемая длительность по прошлым прогонам (или по умолчанию из настроек студии).
 * @property remainingSec оценка остатка от самой проверки (по скорости шагов); `null`, если нет.
 * @property message последняя заметка этапа или причина сбоя.
 * @property log имя файла журнала этапа в `heavy/`.
 */
data class StageState(
    val kind: StageKind,
    val status: StageStatus = StageStatus.PENDING,
    val startedAt: Instant? = null,
    val finishedAt: Instant? = null,
    val done: Int = 0,
    val total: Int = 0,
    val expectedSec: Long? = null,
    val remainingSec: Long? = null,
    val message: String? = null,
    val log: String? = null,
)
