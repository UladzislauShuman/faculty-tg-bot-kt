package shuman.bsu.famcs.loadtest.run.model

import java.time.Duration

/**
 * Отрезок прогона с постоянной нагрузкой: ступень, поток, всплеск, восстановление. По отрезкам считается сводка.
 *
 * @property name подпись в сводке («4 польз.», «3 вопр/с»).
 * @property start начало от старта нагрузки.
 * @property duration длина отрезка.
 * @property load величина нагрузки для графиков (пользователей или вопросов в секунду).
 * @property unit единица нагрузки для подписи оси.
 */
data class Phase(
    val name: String,
    val start: Duration,
    val duration: Duration,
    val load: Double,
    val unit: String,
) {
    /** Конец отрезка от старта нагрузки. */
    val end: Duration get() = start + duration
}
