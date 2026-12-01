package shuman.bsu.famcs.rag.eval

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Параллельный прогон по «дорожкам»: дорожки идут одновременно (не больше [parallelism]), шаги внутри дорожки — строго по порядку.
 *
 * Зачем дорожки: шаги диалога опираются на историю предыдущих шагов того же пользователя, поэтому сценарий нельзя
 * перемешивать — он целиком одна дорожка. Одиночные вопросы и разные сценарии независимы и идут параллельно.
 * При серии из [maxFailuresInRow] сбоев подряд (например, у модели кончилась квота) прогон останавливается: продолжать
 * бессмысленно, а судья потом оценивал бы сотни отказов как неверные ответы.
 *
 * @param parallelism сколько дорожек идёт одновременно; 1 — прежний последовательный прогон.
 * @param maxFailuresInRow после стольких сбоев подряд прогон останавливается; 0 — не останавливаться.
 * @param isFailure считается ли результат сбоем (а не ответом, пусть даже неверным).
 */
class LaneRunner<C, R>(
    private val parallelism: Int,
    private val maxFailuresInRow: Int,
    private val isFailure: (R) -> Boolean,
) {
    init {
        require(parallelism >= 1) { "parallelism должен быть не меньше 1" }
    }

    /**
     * Итог прогона.
     *
     * @property results результаты по исходным элементам; при остановке — только выполненные.
     * @property stopped остановлен ли прогон серией сбоев.
     */
    data class Outcome<C, R>(
        val results: Map<C, R>,
        val stopped: Boolean,
    )

    /**
     * Выполняет все дорожки.
     *
     * @param lanes дорожки; порядок элементов внутри дорожки сохраняется.
     * @param onResult вызывается после каждого шага (под общей блокировкой: можно писать в файл и считать прогресс).
     * @param task выполнение одного шага; должен сам ловить свои ошибки и возвращать результат-сбой.
     */
    fun run(
        lanes: List<List<C>>,
        onResult: (C, R) -> Unit,
        task: (C) -> R,
    ): Outcome<C, R> {
        val results = ConcurrentHashMap<C, R>()
        val stop = AtomicBoolean(false)
        val failuresInRow = AtomicInteger(0)
        val lock = Any()
        val pool = Executors.newFixedThreadPool(parallelism)
        try {
            lanes.forEach { lane ->
                pool.execute {
                    for (item in lane) {
                        if (stop.get()) break
                        val result = task(item)
                        results[item] = result
                        val streak = if (isFailure(result)) {
                            failuresInRow.incrementAndGet()
                        } else {
                            failuresInRow.set(0)
                            0
                        }
                        if (maxFailuresInRow in 1..streak) stop.set(true)
                        synchronized(lock) { onResult(item, result) }
                    }
                }
            }
        } finally {
            pool.shutdown()
            pool.awaitTermination(MAX_RUN_HOURS, TimeUnit.HOURS)
        }
        return Outcome(results, stop.get())
    }

    companion object {
        private const val MAX_RUN_HOURS = 12L

        /**
         * Дорожки для набора вопросов: каждый сценарий — одна дорожка с шагами по порядку, каждый одиночный вопрос — своя дорожка.
         * Порядок дорожек — по первому появлению в наборе, чтобы прогон шёл примерно в порядке набора.
         *
         * @param items элементы набора.
         * @param laneOf ключ дорожки (имя сценария) или `null` у одиночного элемента.
         * @param stepOf номер шага внутри сценария.
         */
        fun <C> lanesOf(
            items: List<C>,
            laneOf: (C) -> String?,
            stepOf: (C) -> Int,
        ): List<List<C>> {
            val lanes = LinkedHashMap<Any, MutableList<C>>()
            items.forEachIndexed { index, item -> lanes.getOrPut(laneOf(item) ?: index) { mutableListOf() } += item }
            return lanes.values.map { lane -> lane.sortedBy(stepOf) }
        }
    }
}
