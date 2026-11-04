package shuman.bsu.famcs.rag.knowledge.glossary

import shuman.bsu.famcs.rag.knowledge.model.AbbreviationCandidate

/**
 * Находит в тексте страницы пары «сокращение — полная форма».
 *
 * Алгоритм Schwartz–Hearst (2003) с поправками для русского текста (`docs/Исследования/2026-10-26 Словарь сокращений и расширение запроса.md`, §2):
 * шаблоны по убыванию надёжности — `LF (далее — SF)`, `LF (SF)`, `SF (LF)`, `SF — LF` в начале строки; полная форма
 * подтверждается совпадением букв сокращения с началами её слов справа налево (служебные «и», «в», «по» пропускаются,
 * строчная «и» в сокращении — союз: «ДМиА»; часть слова после дефиса — тоже начало слова). Стратегия «буквы где угодно в
 * словах» не используется: по исследованию она даёт ложные пары почти без прироста полноты.
 */
class AbbreviationExtractor {
    /**
     * Пары, найденные на странице.
     *
     * @param url адрес страницы.
     * @param text текст страницы (Markdown или простой текст; строки сохраняются — нужны шаблону `SF — LF`).
     */
    fun extract(
        url: String,
        text: String,
    ): List<AbbreviationCandidate> {
        val found = mutableListOf<AbbreviationCandidate>()
        for (match in PARENS.findAll(text)) {
            val inside = match.groupValues[1].trim()
            val before = text.substring(0, match.range.first).substringAfterLast('\n').let(::sentenceTail)
            val further = FURTHER.find(inside)
            when {
                further != null -> {
                    fullFormBefore(further.groupValues[1], before)?.let {
                        found +=
                            AbbreviationCandidate(shortOf(further.groupValues[1]), it, "P1", url)
                    }
                }

                isShort(inside) -> {
                    fullFormBefore(inside, before)?.let { found += AbbreviationCandidate(shortOf(inside), it, "P2", url) }
                }

                else -> {
                    val last = WORD.findAll(before).lastOrNull()?.value
                    if (last != null && isShort(last) && before.trimEnd().endsWith(last)) {
                        val full = inside.substringBefore(';').substringBefore(',').trim()
                        if (coversAll(shortOf(last), full)) found += AbbreviationCandidate(shortOf(last), clean(full), "P3", url)
                    }
                }
            }
        }
        for (line in text.lineSequence()) {
            val dash = LINE_DEFINITION.find(line.trim()) ?: continue
            val short = dash.groupValues[1]
            val full = dash.groupValues[2]
                .substringBefore('.')
                .substringBefore(';')
                .trim()
            if (isShort(short) && coversAll(shortOf(short), full)) found += AbbreviationCandidate(shortOf(short), clean(full), "P4", url)
        }
        return found.filter { it.full.length > it.short.length && !it.full.split(' ').contains(it.short) }
    }

    /**
     * Полная форма перед скобкой: самый короткий хвост текста, начала слов которого дают сокращение. Если перед ней стоит
     * родовое слово («кафедра», «факультет»), оно включается: так полная форма читается без контекста.
     */
    private fun fullFormBefore(
        rawShort: String,
        before: String,
    ): String? {
        val short = shortOf(rawShort)
        // Окно с запасом: сопоставление само берёт самый короткий хвост, а служебные слова букв не дают.
        val window = words(before).takeLast(2 * short.count { it.isLetter() } + WINDOW_EXTRA)
        val start = matches(short, window) ?: return null
        val generic = window.getOrNull(start - 1)?.takeIf(::isGeneric)
        val full = (listOfNotNull(generic) + window.drop(start)).joinToString(" ")
        return clean(full)
    }

    /** Полная форма целиком даёт буквы сокращения (допускается родовое слово в начале: «Кафедра дискретной математики» — «ДМ»). */
    private fun coversAll(
        short: String,
        full: String,
    ): Boolean {
        val tokens = words(full)
        val start = matches(short, tokens) ?: return false
        return start == 0 || (start == 1 && isGeneric(tokens[0]))
    }

    private fun isGeneric(word: String) = normalize(word).take(GENERIC_PREFIX) in GENERIC

    /**
     * Сопоставляет буквы сокращения с началами слов справа налево. Каждое значимое слово полной формы обязано дать букву.
     *
     * @return номер первого слова полной формы в [tokens] или `null`, если буквы не сошлись.
     */
    private fun matches(
        short: String,
        tokens: List<String>,
    ): Int? {
        val letters = short.filter { it.isLetter() }.map { normalize(it.toString()) }
        // Строчная буква в сокращении («ДМиА») — союз, а не начало слова.
        val conjunction = short.filter { it.isLetter() }.map { it.isLowerCase() }
        var i = letters.lastIndex
        var j = tokens.lastIndex
        while (i >= 0 && j >= 0) {
            val word = normalize(tokens[j])
            if (word in STOP) {
                // Строчная «и» в сокращении («ДМиА») — союз «и» в полной форме.
                if (word == "и" && conjunction[i] && letters[i] == "и") i--
                j--
                continue
            }
            val initials = word.split('-').filter { it.isNotEmpty() }.map { it.take(1) }
            val all = initials.size > 1 && i - initials.size + 1 >= 0 && letters.subList(i - initials.size + 1, i + 1) == initials
            when {
                conjunction[i] -> return null
                all -> i -= initials.size
                initials.firstOrNull() == letters[i] -> i--
                else -> return null
            }
            j--
        }
        return if (i < 0) j + 1 else null
    }

    /** Похоже ли слово на сокращение: 2–10 знаков, не меньше двух заглавных, не римское число. */
    private fun isShort(token: String): Boolean {
        val t = token.trim()
        return SHORT.matches(t) && t.count { it.isUpperCase() } >= 2 && !ROMAN.matches(t)
    }

    /** Сокращение без падежного окончания: «ВАКа», «ВАКом» → «ВАК». Несклоняемые («ФПМИ») не меняются. */
    private fun shortOf(token: String): String = CASE_TAIL.matchEntire(token.trim())?.groupValues?.get(1) ?: token.trim()

    /** Хвост текста после конца предыдущего предложения. */
    private fun sentenceTail(text: String): String = text.split(SENTENCE_END).last()

    private fun words(text: String): List<String> = WORD.findAll(text.replace(QUOTES, " ")).map { it.value }.toList()

    private fun clean(text: String) = text.replace(QUOTES, "").replace(SPACES, " ").trim()

    private fun normalize(text: String) = text.lowercase().replace('ё', 'е')

    private companion object {
        val PARENS = Regex("\\(([^()\\n]{2,120})\\)")
        val FURTHER =
            Regex("^(?:далее(?: по тексту)?\\s*[—–-]\\s*|сокр\\.\\s*|сокращ[её]нно\\s*[—–-]?\\s*)([A-ZА-ЯЁ][A-Za-zА-Яа-яЁё0-9-]{1,9})$")
        val LINE_DEFINITION = Regex("^[-*•]?\\s*([A-ZА-ЯЁ][A-Za-zА-Яа-яЁё0-9-]{1,9})\\s*(?:[—–]|:)\\s+(.{5,150})$")
        val SHORT = Regex("[A-ZА-ЯЁ][A-Za-zА-Яа-яЁё0-9-]{1,9}")
        val CASE_TAIL = Regex("([A-ZА-ЯЁ]{2,}[A-ZА-ЯЁ0-9]*)-?[а-яё]{1,3}")
        val ROMAN = Regex("[IVXLC]+")
        val WORD = Regex("[A-Za-zА-Яа-яЁё0-9]+(?:-[A-Za-zА-Яа-яЁё0-9]+)*")
        val SENTENCE_END = Regex("[.!?:;](?:\\s|$)")
        val QUOTES = Regex("[«»\"“”„]")
        val SPACES = Regex("\\s+")

        /** Служебные слова, которые не дают букв сокращению. */
        val STOP = setOf("и", "в", "во", "по", "для", "при", "с", "со", "на", "о", "об", "к", "от", "из")

        /** Родовые слова, которые включаются в полную форму, даже если сокращение их не называет. */
        val GENERIC = setOf("кафедр", "факуль", "лабора", "центр", "отдел", "инстит", "универ", "сектор", "совет")
        const val GENERIC_PREFIX = 6
        const val WINDOW_EXTRA = 5
    }
}
