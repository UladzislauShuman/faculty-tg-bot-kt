package shuman.bsu.famcs.rag.assistant.intent.classifier

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.CascadeIntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Порядок каскада: дешёвый шаг, если уверен, решает сам; модель спрашивается только после них; проба поиском — только после GENERAL. */
class CascadeIntentClassifierTest {
    /** Классификатор-модель, который запоминает, что его спросили. */
    private class CountingLlm(
        private val intent: Intent,
    ) : IntentClassifier {
        var calls = 0

        override suspend fun classify(query: String): Intent {
            calls++
            return intent
        }
    }

    /** Проба поиском с заданным ответом и счётчиком вызовов. */
    private class CountingProbe(
        private val found: Boolean,
    ) : SearchProbe {
        var calls = 0

        override suspend fun found(query: String): Boolean {
            calls++
            return found
        }
    }

    private val meters = SimpleMeterRegistry()

    private fun cascade(
        rules: IntentStage? = null,
        router: IntentStage? = null,
        llm: IntentClassifier,
        probe: SearchProbe? = null,
    ) = CascadeIntentClassifier(rules, router, llm, probe, meters)

    @Test
    fun `уверенные правила решают без роутера и модели`() = runTest {
        val llm = CountingLlm(Intent.GENERAL)
        var routerCalls = 0

        val router = IntentStage {
            routerCalls++
            Intent.GENERAL
        }

        val intent = cascade(rules = { Intent.RAG }, router = router, llm = llm).classify("декан ФПМИ")

        assertEquals(Intent.RAG, intent)
        assertEquals(0, routerCalls)
        assertEquals(0, llm.calls)
        assertEquals(1.0, meters.counter("bot.intent.decided", "stage", "rules", "intent", "RAG").count())
    }

    @Test
    fun `неуверенные правила передают решение роутеру`() = runTest {
        val llm = CountingLlm(Intent.GENERAL)

        assertEquals(Intent.SMALLTALK, cascade(rules = { null }, router = { Intent.SMALLTALK }, llm = llm).classify("ты кто?"))
        assertEquals(0, llm.calls)
    }

    @Test
    fun `без уверенных дешёвых шагов решает модель`() = runTest {
        val llm = CountingLlm(Intent.SCHEDULE)

        assertEquals(Intent.SCHEDULE, cascade(rules = { null }, router = { null }, llm = llm).classify("когда пары?"))
        assertEquals(1, llm.calls)
    }

    @Test
    fun `GENERAL от модели возвращается в RAG, если поиск уверенно нашёл раздел`() = runTest {
        val probe = CountingProbe(found = true)

        assertEquals(
            Intent.RAG,
            cascade(llm = CountingLlm(Intent.GENERAL), probe = probe).classify("какие законы регулируют распределение?"),
        )
        assertEquals(1, probe.calls)
    }

    @Test
    fun `GENERAL от модели остаётся, если поиск ничего уверенного не нашёл`() = runTest {
        assertEquals(
            Intent.GENERAL,
            cascade(llm = CountingLlm(Intent.GENERAL), probe = CountingProbe(found = false)).classify("столица Франции?"),
        )
    }

    @Test
    fun `проба поиском не вызывается для других веток`() = runTest {
        val probe = CountingProbe(found = true)

        assertEquals(Intent.SMALLTALK, cascade(llm = CountingLlm(Intent.SMALLTALK), probe = probe).classify("что ты умеешь?"))
        assertEquals(0, probe.calls)
    }

    @Test
    fun `все шаги кроме модели выключены - каскад ведёт себя как модель`() = runTest {
        val llm = CountingLlm(Intent.GENERAL)

        assertEquals(Intent.GENERAL, cascade(llm = llm).classify("2+2?"))
        assertTrue(llm.calls == 1)
    }
}
