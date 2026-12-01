package shuman.bsu.famcs.studio.execution.model

/**
 * Строка прогресса из файла событий проверок (`heavy/events.jsonl`, пишет `EvalProgress` бота).
 *
 * @property stage этап проверки («Сбор ответов», «Судья»).
 * @property done сколько шагов сделано.
 * @property total сколько всего.
 * @property elapsedSec прошло секунд.
 * @property remainingSec осталось секунд по оценке проверки.
 * @property note заметка («готово»).
 * @property time время события (ISO-8601).
 */
data class ProgressEvent(
    val stage: String,
    val done: Int,
    val total: Int,
    val elapsedSec: Long,
    val remainingSec: Long,
    val note: String? = null,
    val time: String? = null,
)
