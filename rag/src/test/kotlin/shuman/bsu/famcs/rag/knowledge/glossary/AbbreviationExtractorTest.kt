package shuman.bsu.famcs.rag.knowledge.glossary

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AbbreviationExtractorTest {
    private val extractor = AbbreviationExtractor()

    private fun pairs(text: String) = extractor.extract("https://fpmi.bsu.by/x", text).map { it.short to it.full }

    @Test
    fun `полная форма перед сокращением в скобках, служебное «и» пропускается`() {
        val found = pairs("Приглашаем на факультет прикладной математики и информатики (ФПМИ) всех желающих.")

        assertEquals(listOf("ФПМИ" to "факультет прикладной математики и информатики"), found)
    }

    @Test
    fun `в косвенном падеже пара тоже находится, лишние слова слева не входят`() {
        val found = pairs("Студенты учатся на факультете прикладной математики и информатики (ФПМИ).")

        assertEquals(listOf("ФПМИ" to "факультете прикладной математики и информатики"), found)
    }

    @Test
    fun `строчная «и» в сокращении — союз, родовое слово «кафедра» входит в полную форму`() {
        val found = pairs("Занятия ведёт кафедра дискретной математики и алгоритмики (ДМиА).")

        assertEquals(listOf("ДМиА" to "кафедра дискретной математики и алгоритмики"), found)
    }

    @Test
    fun `дефис даёт две буквы`() {
        val found = pairs("Идёт научно-исследовательская работа студентов (НИРС).")

        assertEquals(listOf("НИРС" to "научно-исследовательская работа студентов"), found)
    }

    @Test
    fun `шаблоны «далее —», «SF (LF)» и «SF — LF» в начале строки`() {
        val text = """
            Белорусский государственный университет (далее — БГУ) объявляет приём.
            Команда участвовала в IMC (International Mathematics Competition) в Болгарии.
            ВАК — Высшая аттестационная комиссия
        """.trimIndent()

        val found = pairs(text).toSet()

        assertTrue("БГУ" to "Белорусский государственный университет" in found, "$found")
        assertTrue("IMC" to "International Mathematics Competition" in found, "$found")
        assertTrue("ВАК" to "Высшая аттестационная комиссия" in found, "$found")
    }

    @Test
    fun `буквы не сходятся — пары нет, римские числа не сокращения`() {
        assertEquals(emptyList(), pairs("Проходит олимпиада по программированию (ФПМИ)."))
        assertEquals(emptyList(), pairs("Этап олимпиады (II) прошёл успешно."))
    }
}
