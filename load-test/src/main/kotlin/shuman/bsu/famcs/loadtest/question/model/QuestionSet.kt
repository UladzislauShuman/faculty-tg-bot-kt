package shuman.bsu.famcs.loadtest.question.model

/**
 * Вопросы для нагрузки.
 *
 * @property singles одиночные вопросы.
 * @property dialogs диалоги: шаги одного пользователя по порядку.
 */
data class QuestionSet(
    val singles: List<String>,
    val dialogs: List<List<String>>,
) {
    /**
     * Все разные вопросы набора для одиночной нагрузки: одиночные и шаги диалогов. Одиночных в наборе мало (86 из 223),
     * и без шагов диалогов ступени уже на середине пошли бы по второму кругу.
     */
    val pool: List<String> get() = (singles + dialogs.flatten()).distinct()
}
