package shuman.bsu.famcs.loadtest.question.service

import shuman.bsu.famcs.loadtest.question.model.PickedQuestion
import shuman.bsu.famcs.loadtest.question.model.QuestionKind
import kotlin.random.Random

/**
 * Выдаёт вопросы виртуальным пользователям. С долей [repeatShare] — из короткого списка популярных (кэш поиска может сработать),
 * иначе — следующий ещё не заданный вопрос. Когда набор кончился, вопросы идут по второму кругу с пометкой [QuestionKind.REUSED].
 * Порядок задаётся сидом: повторный прогон получает те же вопросы. Gatling вызывает [next] из многих потоков, поэтому выдача под замком.
 *
 * @param questions одиночные вопросы набора.
 * @param repeatShare доля популярных повторов, от 0 до 1.
 * @param hotCount размер списка популярных.
 * @param seed сид перемешивания и выбора.
 */
class QuestionPicker(
    questions: List<String>,
    private val repeatShare: Double,
    hotCount: Int,
    seed: Long,
) {
    private val random = Random(seed)
    private val shuffled = questions.distinct().shuffled(random)
    private val hot = if (repeatShare > 0) shuffled.take(hotCount) else emptyList()
    private val pool = shuffled.drop(hot.size)
    private var issued = 0
    private val lock = Any()

    init {
        require(pool.isNotEmpty()) { "Нет вопросов для нагрузки: набор пуст или весь ушёл в список популярных" }
    }

    /** Следующий вопрос. */
    fun next(): PickedQuestion = synchronized(lock) {
        if (hot.isNotEmpty() && random.nextDouble() < repeatShare) return PickedQuestion(hot[random.nextInt(hot.size)], QuestionKind.HOT)
        val kind = if (issued < pool.size) QuestionKind.UNIQUE else QuestionKind.REUSED
        PickedQuestion(pool[issued % pool.size], kind).also { issued++ }
    }
}
