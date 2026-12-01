package shuman.bsu.famcs.studio.catalog.service

import shuman.bsu.famcs.studio.catalog.model.ParameterInfo

/**
 * Читает YAML настроек построчно и берёт у каждого ключа подпись — комментарии над ним.
 *
 * Свой разбор, а не библиотека YAML: библиотеки теряют комментарии, а подписи — главное, что нужно человеку в конструкторе.
 * Понимает то, что есть в `application.yaml` бота: вложенные ключи, значения в строке, списки скаляров (`- a` и `[a, b]`),
 * списки объектов (`- { … }`) — такие помечаются непереопределяемыми.
 */
class YamlCommentParser {
    /**
     * Параметры файла в порядке появления.
     *
     * @param text содержимое YAML.
     * @param profile имя профиля для пометки источника (`base` или `qwen`).
     */
    fun parse(
        text: String,
        profile: String,
    ): List<ParameterInfo> {
        val result = linkedMapOf<String, ParameterInfo>()
        val stack = ArrayDeque<Pair<Int, String>>()
        val comments = mutableListOf<String>()
        val listItems = linkedMapOf<String, MutableList<String>>()
        val complexLists = mutableSetOf<String>()
        val listDescriptions = mutableMapOf<String, String>()
        for (raw in text.lines()) {
            val stripped = raw.trimStart()
            val indent = raw.length - stripped.length
            when {
                stripped.isEmpty() -> {
                    comments.clear()
                }

                stripped.startsWith("#") -> {
                    comments += stripped.removePrefix("#").trim()
                }

                stripped.startsWith("- ") || stripped == "-" -> {
                    val parent = stack.joinToString(".") { it.second }
                    val item = stripped.removePrefix("-").trim()
                    if (item.startsWith("{") ||
                        KEY.matches(item)
                    ) {
                        complexLists += parent
                    } else {
                        listItems.getOrPut(parent) { mutableListOf() } +=
                            unquote(cutComment(item))
                    }
                    comments.clear()
                }

                else -> {
                    val match = KEY.matchEntire(stripped) ?: continue
                    while (stack.isNotEmpty() && stack.last().first >= indent) stack.removeLast()
                    val key = unquote(match.groupValues[1])
                    val path = (stack.map { it.second } + key).joinToString(".")
                    val value = cutComment(match.groupValues[2]).trim()
                    val description = comments.joinToString(" ")
                    if (value.isEmpty()) {
                        stack.addLast(indent to key)
                        if (description.isNotBlank()) listDescriptions[path] = description
                    } else {
                        result[path] =
                            ParameterInfo(path, unquote(value), description, overridable = !key.startsWith("["), profile = profile)
                    }
                    comments.clear()
                }
            }
        }
        // Списки скаляров становятся одним параметром «через запятую»: так их и принимает Spring из переменной окружения.
        listItems.filterKeys { it !in complexLists }.forEach { (path, items) ->
            result[path] =
                ParameterInfo(path, items.joinToString(","), listDescriptions[path].orEmpty(), overridable = true, profile = profile)
        }
        complexLists.forEach { path ->
            result[path] =
                ParameterInfo(path, "<список объектов>", listDescriptions[path].orEmpty(), overridable = false, profile = profile)
        }
        return result.values.toList()
    }

    /** Убирает комментарий в конце строки: `#` после пробела и вне кавычек. */
    private fun cutComment(value: String): String {
        var quote: Char? = null
        for ((i, c) in value.withIndex()) {
            when {
                quote != null && c == quote -> quote = null
                quote == null && (c == '"' || c == '\'') -> quote = c
                quote == null && c == '#' && (i == 0 || value[i - 1] == ' ') -> return value.substring(0, i)
            }
        }
        return value
    }

    /** Снимает кавычки вокруг значения или ключа. */
    private fun unquote(value: String): String {
        val v = value.trim()
        return if (v.length >= 2 &&
            ((v.first() == '"' && v.last() == '"') || (v.first() == '\'' && v.last() == '\''))
        ) {
            v.substring(1, v.length - 1)
        } else {
            v
        }
    }

    private companion object {
        /** Ключ и необязательное значение: `top-n: 10`, `"[enable_thinking]": "false"`, `roles:`. */
        val KEY = Regex("(\"[^\"]+\"|'[^']+'|[A-Za-z0-9_.\\-\\[\\]]+):(?:\\s+(.*))?")
    }
}
