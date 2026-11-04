package shuman.bsu.famcs.rag.knowledge.glossary

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.knowledge.model.AbbreviationCandidate
import shuman.bsu.famcs.rag.knowledge.model.GlossaryEntry
import shuman.bsu.famcs.rag.knowledge.sparse.implementation.RussianTextAnalyzer
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlossaryTest {
    private val glossary = Glossary(
        listOf(
            GlossaryEntry("ФПМИ", "факультет прикладной математики и информатики", everywhere = true),
            GlossaryEntry("НИРС", "научно-исследовательская работа студентов"),
            GlossaryEntry("ТП", "кафедра технологий программирования"),
            GlossaryEntry("МО", "что-то многозначное", ambiguous = true),
        ),
    )

    @Test
    fun `сокращение дополняется полной формой, «везде» не идёт в поиск по словам`() {
        val expansion = glossary.expand("кто нынешний декан ФПМИ")!!

        assertEquals("кто нынешний декан ФПМИ (факультет прикладной математики и информатики)", expansion.expandedQuery)
        assertEquals("", expansion.addedText)
        assertEquals(listOf("ФПМИ"), expansion.applied)
    }

    @Test
    fun `строчными узнаются сокращения от трёх букв, падежное окончание отрезается`() {
        assertEquals(listOf("НИРС"), glossary.expand("как попасть в нирс")?.applied)
        assertEquals(listOf("НИРС"), glossary.expand("конференция НИРСа")?.applied)
        assertNull(glossary.expand("сдать тп до пятницы"), "двухбуквенное строчными — обычное слово")
        assertEquals("кафедра технологий программирования", glossary.expand("где кафедра ТП")?.addedText)
    }

    @Test
    fun `многозначное сокращение и запрос без сокращений не раскрываются`() {
        assertNull(glossary.expand("что такое МО"))
        assertNull(glossary.expand("когда сессия"))
    }

    @Test
    fun `словарь читается из YAML`() {
        val loaded = Glossary.fromYaml("- short: БГУ\n  full: Белорусский государственный университет\n  everywhere: true\n")

        assertEquals(
            "Белорусский государственный университет",
            loaded
                .expand("сайт БГУ")
                ?.expandedQuery
                ?.substringAfter("(")
                ?.removeSuffix(")"),
        )
    }

    @Test
    fun `при сборке падежи склеиваются, двузначное сокращение помечается, частое — «везде»`() {
        fun c(
            short: String,
            full: String,
            url: String,
        ) = AbbreviationCandidate(short, full, "P2", url)
        val candidates = listOf(
            c("ФПМИ", "факультет прикладной математики и информатики", "a"),
            c("ФПМИ", "факультета прикладной математики и информатики", "b"),
            c("ПМ", "прикладная математика", "a"),
            c("ПМ", "прикладная математика", "b"),
            c("ПМ", "производственная мастерская", "c"),
            c("ПМ", "производственная мастерская", "d"),
        )

        val rows = GlossaryBuilder(RussianTextAnalyzer(40)).build(candidates, mapOf("ФПМИ" to 4, "ПМ" to 2), totalPages = 4)

        val fpmi = rows.single { it.short == "ФПМИ" }
        assertEquals(2, fpmi.pages, "падежи — одна группа")
        assertTrue(fpmi.everywhere)
        assertTrue(rows.filter { it.short == "ПМ" }.all { it.ambiguous })
    }
}
