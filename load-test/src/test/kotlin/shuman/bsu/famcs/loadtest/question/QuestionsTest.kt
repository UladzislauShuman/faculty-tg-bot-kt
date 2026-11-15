package shuman.bsu.famcs.loadtest.question

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import shuman.bsu.famcs.loadtest.question.model.QuestionKind
import shuman.bsu.famcs.loadtest.question.service.DialogPicker
import shuman.bsu.famcs.loadtest.question.service.QuestionPicker
import shuman.bsu.famcs.loadtest.question.service.QuestionSetLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Вопросы для нагрузки: чтение набора, запрет отложенной выборки, повторы и второй круг. */
class QuestionsTest {
    @TempDir
    lateinit var dir: Path

    private fun set(name: String = "qa.yaml"): Path = dir.resolve(name).also {
        Files.writeString(
            it,
            """
            - url: "https://fpmi.bsu.by/about"
              questions:
                - q: "Кто декан?"
                  a: "Орлович"
                - q: "Когда открыт ФПМИ?"
              scenarios:
                - name: "Диалог"
                  steps:
                    - q: "Кто был первым деканом?"
                    - q: "До какого года он руководил?"
                    - q: "А кто после него?"
            - url: "https://fpmi.bsu.by/off"
              enabled: false
              questions:
                - q: "Выключенный вопрос"
            """.trimIndent(),
        )
    }

    @Test
    fun `читаются одиночные вопросы и диалоги включённых блоков`() {
        val questions = QuestionSetLoader().load(listOf(set()))

        assertEquals(listOf("Кто декан?", "Когда открыт ФПМИ?"), questions.singles)
        assertEquals(listOf(listOf("Кто был первым деканом?", "До какого года он руководил?", "А кто после него?")), questions.dialogs)
    }

    @Test
    fun `отложенную выборку читать нельзя`() {
        Files.createDirectories(dir.resolve("holdout"))
        val hidden = dir.resolve("holdout").resolve("qa.yaml").also { Files.copy(set(), it) }

        assertFailsWith<IllegalArgumentException> { QuestionSetLoader().load(listOf(hidden)) }
    }

    @Test
    fun `без повторов вопросы идут по одному разу, потом второй круг с пометкой REUSED`() {
        val picker = QuestionPicker(listOf("a", "b", "c"), repeatShare = 0.0, hotCount = 0, seed = 1)

        val picked = List(5) { picker.next() }

        assertEquals(setOf("a", "b", "c"), picked.take(3).map { it.text }.toSet())
        assertTrue(picked.take(3).all { it.kind == QuestionKind.UNIQUE })
        assertTrue(picked.drop(3).all { it.kind == QuestionKind.REUSED })
    }

    @Test
    fun `доля повторов близка к заданной, популярные не попадают в первый круг`() {
        val questions = List(200) { "вопрос $it" }
        val picker = QuestionPicker(questions, repeatShare = 0.5, hotCount = 10, seed = 7)

        val picked = List(1000) { picker.next() }
        val hot = picked.filter { it.kind == QuestionKind.HOT }

        assertTrue(hot.size in 430..570, "повторов ${hot.size} из 1000")
        assertEquals(10, hot.map { it.text }.toSet().size)
        val unique = picked.filter { it.kind == QuestionKind.UNIQUE }.map { it.text }.toSet()
        assertTrue(hot.none { it.text in unique })
    }

    @Test
    fun `диалог берёт первые шаги сценария не меньше и не больше заданного`() {
        val picker = DialogPicker(listOf(List(6) { "шаг $it" }), minSteps = 3, maxSteps = 5, seed = 3)

        repeat(20) {
            val dialog = picker.next()
            assertTrue(dialog.size in 3..5)
            assertEquals("шаг 0", dialog.first())
        }
    }
}
