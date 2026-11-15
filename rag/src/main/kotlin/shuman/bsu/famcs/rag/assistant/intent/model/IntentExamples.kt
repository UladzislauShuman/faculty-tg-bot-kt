package shuman.bsu.famcs.rag.assistant.intent.model

import org.yaml.snakeyaml.Yaml

/**
 * Примеры запросов каждой ветки для семантического роутера (файл `intent-examples.yaml`).
 *
 * Примеры не должны совпадать с вопросами проверочных наборов: иначе роутер «выучит» проверку и замер покажет лишнее.
 *
 * @property examples ветка → примеры запросов.
 */
data class IntentExamples(
    val examples: Map<Intent, List<String>>,
) {
    companion object {
        /**
         * Читает примеры из YAML: ключ — название ветки (`RAG`, `GENERAL`, `SMALLTALK`, `SCHEDULE`), значение — список запросов.
         *
         * @param yaml текст файла.
         */
        fun fromYaml(yaml: String): IntentExamples {
            val root = Yaml().load<Map<String, List<String>>?>(yaml).orEmpty()
            return IntentExamples(root.map { (name, texts) -> Intent.valueOf(name) to texts }.toMap())
        }
    }
}
