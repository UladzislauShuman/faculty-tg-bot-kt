package shuman.bsu.famcs.rag.knowledge.model

/**
 * Пара «сокращение — полная форма», найденная на одной странице.
 *
 * @property short сокращение (`ФПМИ`).
 * @property full полная форма, как она стоит в тексте (`факультета прикладной математики и информатики`).
 * @property pattern шаблон, по которому найдена пара: `P1` «(далее — SF)», `P2` «LF (SF)», `P3` «SF (LF)», `P4` «SF — LF» в начале строки.
 * @property url страница, где найдена пара.
 */
data class AbbreviationCandidate(
    val short: String,
    val full: String,
    val pattern: String,
    val url: String,
)
