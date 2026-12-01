package shuman.bsu.famcs.rag.assistant.intent.classifier

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.RuleIntentStage
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentRules
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Правила по словам на настоящем файле `intent-rules.yaml`: в RAG и SCHEDULE ведут слова, в GENERAL правила не ведут никогда. */
class RuleIntentStageTest {
    private val stage = RuleIntentStage(
        IntentRules.fromYaml(
            requireNotNull(javaClass.getResourceAsStream("/intent-rules.yaml")).use { it.readBytes().toString(Charsets.UTF_8) },
        ),
        GreetingMatcher(),
    )

    @Test
    fun `приветствие - SMALLTALK без модели`() = runTest {
        assertEquals(Intent.SMALLTALK, stage.decide("Привет!"))
    }

    @Test
    fun `слова о факультете в любом падеже и регистре - RAG`() = runTest {
        assertEquals(Intent.RAG, stage.decide("Кто декан ФПМИ?"))
        assertEquals(Intent.RAG, stage.decide("как получить стипендию"))
        assertEquals(Intent.RAG, stage.decide("Какие машины серии «Минск» появились позже в БГУ?"))
    }

    @Test
    fun `расписание проверяется раньше факультета`() = runTest {
        assertEquals(Intent.SCHEDULE, stage.decide("Где расписание сессии ФПМИ?"))
    }

    @Test
    fun `без знакомых слов шаг не решает`() = runTest {
        assertNull(stage.decide("Сколько будет 15 умножить на 17?"))
        assertNull(stage.decide("Напиши функцию сортировки на Python"))
    }

    @Test
    fun `частые учебные термины не уводят общий вопрос в RAG`() = runTest {
        assertNull(stage.decide("Что такое нормальное распределение?"))
        assertNull(stage.decide("Как хранить HTTP-сессии на сервере?"))
    }

    @Test
    fun `слово целиком - часть другого слова не срабатывает`() = runTest {
        // «бгу» не должно находиться внутри других слов, «нир» — внутри «минирование».
        assertNull(stage.decide("Что такое минирование данных?"))
    }
}
