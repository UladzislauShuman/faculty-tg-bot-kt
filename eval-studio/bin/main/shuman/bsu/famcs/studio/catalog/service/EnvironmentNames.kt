package shuman.bsu.famcs.studio.catalog.service

/**
 * Имя переменной окружения для ключа настроек Spring: так переопределение доходит до бота в Docker.
 * Правило Spring Boot для переменных окружения: точки → `_`, дефисы убираются, индексы списков — `_N_`, всё заглавными.
 */
object EnvironmentNames {
    /**
     * Переменная для ключа: `bot.knowledge.reranker.top-n` → `BOT_KNOWLEDGE_RERANKER_TOPN`.
     *
     * @param key ключ настроек.
     */
    fun of(key: String): String = key
        .replace(Regex("\\[(\\d+)]"), "_$1_")
        .replace("-", "")
        .replace('.', '_')
        .replace("__", "_")
        .trimEnd('_')
        .uppercase()
}
