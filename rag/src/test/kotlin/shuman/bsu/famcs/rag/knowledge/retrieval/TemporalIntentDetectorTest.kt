package shuman.bsu.famcs.rag.knowledge.retrieval

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import shuman.bsu.famcs.rag.knowledge.model.TemporalIntent
import shuman.bsu.famcs.rag.knowledge.model.TemporalMode
import shuman.bsu.famcs.rag.testsupport.MutableClock
import java.time.Instant
import kotlin.test.assertEquals

class TemporalIntentDetectorTest {
    // 26 октября 2026: «в прошлом году» — 2025.
    private val detector = TemporalIntentDetector(MutableClock(Instant.parse("2026-10-26T10:00:00Z")))

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "кто декан ФПМИ|CURRENT",
            "кто нынешний декан|CURRENT",
            "где находится деканат|CURRENT",
            "какой сейчас проходной балл на информатику|CURRENT",
            "телефон приёмной 209-50-63|CURRENT",
            "кабинет 4512|CURRENT",
            "расписание первого курса|CURRENT",
            "когда первая сессия|CURRENT",
            "были ли изменения в расписании|CURRENT",
            "кто был первым деканом ФПМИ|HISTORICAL",
            "когда был первый выпуск|HISTORICAL",
            "кто был первым деканом|HISTORICAL",
            "история факультета|HISTORICAL",
            "когда был открыт ФПМИ|HISTORICAL",
            "когда основан факультет|HISTORICAL",
            "в каком году создана кафедра|HISTORICAL",
            "какие деканы были раньше|HISTORICAL",
            "кто был деканом в 2010|AS_OF",
            "правила приёма 2024|AS_OF",
            "проходной балл в прошлом году|AS_OF",
            "план приёма на 2024/2025 учебный год|AS_OF",
        ],
    )
    fun `режим вопроса по правилам`(
        question: String,
        mode: TemporalMode,
    ) {
        assertEquals(mode, detector.of(question).mode)
    }

    @Test
    fun `относительные годы считаются от сегодняшней даты`() {
        assertEquals(setOf(2025), detector.of("проходной балл в прошлом году").years)
        assertEquals(setOf(2024), detector.of("что было в позапрошлом году").years)
        assertEquals(setOf(2026), detector.of("сколько мест в этом году").years)
        assertEquals(setOf(2027), detector.of("приём в следующем году").years)
    }

    @Test
    fun `год важнее исторических слов`() {
        assertEquals(TemporalIntent(TemporalMode.AS_OF, setOf(2023)), detector.of("какой был проходной балл в 2023"))
    }

    @Test
    fun `год, придуманный переписчиком, не переключает режим`() {
        val intent = detector.detect(question = "кто декан", query = "кто декан ФПМИ в 2014 году")

        assertEquals(TemporalIntent.CURRENT, intent)
    }

    @Test
    fun `год из истории диалога переписчик подставлять может`() {
        val intent = detector.detect(
            question = "а сколько бюджетных мест?",
            query = "сколько бюджетных мест по правилам приёма 2024",
            history = "Какие правила приёма 2024?",
        )

        assertEquals(TemporalIntent(TemporalMode.AS_OF, setOf(2024)), intent)
    }

    @Test
    fun `исторический вопрос остаётся историческим, даже если переписчик убрал «был»`() {
        val intent = detector.detect(question = "кто был первым деканом", query = "первый декан ФПМИ")

        assertEquals(TemporalMode.HISTORICAL, intent.mode)
    }
}
