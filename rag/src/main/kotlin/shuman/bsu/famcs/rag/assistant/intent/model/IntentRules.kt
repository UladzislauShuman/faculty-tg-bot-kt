package shuman.bsu.famcs.rag.assistant.intent.model

import org.yaml.snakeyaml.Yaml

/**
 * Правила выбора ветки по словам запроса (файл `intent-rules.yaml`).
 *
 * Правила ведут только в RAG и SCHEDULE, никогда в GENERAL: слово «декан» может стоять и в общем вопросе,
 * но ошибка в сторону поиска стоит одного лишнего поиска, а ошибка в другую сторону лишает человека ответа по документам.
 *
 * @property rag шаблоны, по которым запрос считается вопросом о факультете.
 * @property schedule шаблоны вопросов о расписании.
 */
data class IntentRules(
    val rag: List<Regex>,
    val schedule: List<Regex>,
) {
    companion object {
        /** Правил нет: шаг ничего не решает. */
        val EMPTY = IntentRules(emptyList(), emptyList())

        /**
         * Читает правила из YAML: списки регулярных выражений `rag` и `schedule`. Регистр не учитывается, `\w` понимает кириллицу.
         *
         * @param yaml текст файла.
         */
        fun fromYaml(yaml: String): IntentRules {
            val root = Yaml().load<Map<String, List<String>>?>(yaml).orEmpty()

            fun patterns(key: String) = root[key].orEmpty().map { Regex("(?U)$it", RegexOption.IGNORE_CASE) }
            return IntentRules(rag = patterns("rag"), schedule = patterns("schedule"))
        }
    }
}
