package shuman.bsu.famcs.loadtest.question.service

import kotlin.random.Random

/**
 * Выдаёт диалоги: сценарии набора по кругу, у каждого берутся первые [minSteps]–[maxSteps] шагов
 * (короче — сколько есть). Первые шаги, а не случайные: следующий шаг опирается на историю предыдущих.
 *
 * @param dialogs сценарии набора.
 * @param minSteps наименьшая длина диалога.
 * @param maxSteps наибольшая длина диалога.
 * @param seed сид перемешивания и выбора длины.
 */
class DialogPicker(
    dialogs: List<List<String>>,
    private val minSteps: Int,
    private val maxSteps: Int,
    seed: Long,
) {
    private val random = Random(seed)
    private val shuffled = dialogs.filter { it.size >= MIN_DIALOG_STEPS }.shuffled(random)
    private var issued = 0
    private val lock = Any()

    init {
        require(shuffled.isNotEmpty()) { "Нет диалогов из $MIN_DIALOG_STEPS и более шагов" }
    }

    /** Следующий диалог: шаги по порядку. */
    fun next(): List<String> = synchronized(lock) {
        val dialog = shuffled[issued++ % shuffled.size]
        dialog.take(random.nextInt(minSteps, maxSteps + 1))
    }

    private companion object {
        /** Диалог из одного вопроса переписчика не нагружает. */
        const val MIN_DIALOG_STEPS = 2
    }
}
