package shuman.bsu.famcs.rag.knowledge.model

/**
 * Строка словаря сокращений.
 *
 * @property short сокращение (`ФПМИ`).
 * @property full полная форма в именительном падеже (`факультет прикладной математики и информатики`).
 * @property everywhere сокращение есть почти на каждой странице: его полная форма в поиске по словам бесполезна (она тоже везде)
 * и добавляется только во второй поиск по смыслу.
 * @property ambiguous у сокращения несколько значений: оно не раскрывается.
 */
data class GlossaryEntry(
    val short: String,
    val full: String,
    val everywhere: Boolean = false,
    val ambiguous: Boolean = false,
)
