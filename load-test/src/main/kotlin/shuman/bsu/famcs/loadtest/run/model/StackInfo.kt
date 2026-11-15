package shuman.bsu.famcs.loadtest.run.model

/**
 * Условия прогона, которые знает только скрипт запуска (`run-load.sh` передаёт их переменными `LOAD_STACK_*`).
 *
 * @property hardware `mac` или `vps-4cpu-8g`.
 * @property llm `stub` (заглушка) или `qwen` (настоящая модель).
 * @property stubLimits включена ли имитация лимитов провайдера.
 * @property ragRevision коммит бота и пометка о незакоммиченных правках.
 * @property searchCache записей кэша поиска; 0 — выключен.
 * @property overlays дополнительные наложения compose (настройки бота для замера улучшения).
 * @property power источник питания Mac: от батареи macOS снижает частоту процессора.
 * @property label подпись прогона; пустая — базовый прогон.
 */
data class StackInfo(
    val hardware: String,
    val llm: String,
    val stubLimits: String,
    val ragRevision: String,
    val searchCache: String,
    val overlays: String,
    val power: String,
    val label: String,
) {
    companion object {
        /** Из окружения; без скрипта запуска — «не задано». */
        fun fromEnvironment(env: Map<String, String> = System.getenv()) = StackInfo(
            hardware = env["LOAD_STACK_HARDWARE"] ?: UNKNOWN,
            llm = env["LOAD_STACK_LLM"] ?: UNKNOWN,
            stubLimits = env["LOAD_STACK_STUB_LIMITS"] ?: UNKNOWN,
            ragRevision = env["LOAD_STACK_RAG_REV"] ?: UNKNOWN,
            searchCache = env["LOAD_STACK_SEARCH_CACHE"] ?: UNKNOWN,
            overlays = env["LOAD_STACK_OVERLAYS"] ?: UNKNOWN,
            power = env["LOAD_STACK_POWER"] ?: UNKNOWN,
            label = env["LOAD_RUN_LABEL"].orEmpty(),
        )

        private const val UNKNOWN = "не задано"
    }
}
