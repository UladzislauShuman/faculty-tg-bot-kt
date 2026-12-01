package shuman.bsu.famcs.rag.eval

import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LaneRunnerTest {
    /** Шаг набора: сценарий (или `null`), номер шага, номер вопроса. */
    private data class Item(
        val scenario: String?,
        val step: Int,
        val id: Int,
    )

    private val items = listOf(
        Item(null, 0, 1),
        Item("декан", 0, 2),
        Item("декан", 1, 3),
        Item("декан", 2, 4),
        Item(null, 0, 5),
        Item("магистратура", 0, 6),
        Item("магистратура", 1, 7),
        Item(null, 0, 8),
    )

    @Test
    fun `сценарий — одна дорожка с шагами по порядку, одиночные вопросы — отдельные дорожки`() {
        val lanes = LaneRunner.lanesOf(items, { it.scenario }, { it.step })

        assertEquals(listOf(listOf(1), listOf(2, 3, 4), listOf(5), listOf(6, 7), listOf(8)), lanes.map { lane -> lane.map { it.id } })
    }

    @Test
    fun `дорожки идут параллельно, а шаги диалога не перемешиваются`() {
        val started = Collections.synchronizedList(mutableListOf<Item>())
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val random = Random(42)
        val runner = LaneRunner<Item, String>(parallelism = 3, maxFailuresInRow = 0) { false }

        val outcome = runner.run(LaneRunner.lanesOf(items, { it.scenario }, { it.step }), { _, _ -> }) { item ->
            started += item
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(20L + random.nextLong(30))
            running.decrementAndGet()
            "ответ ${item.id}"
        }

        assertEquals(items.size, outcome.results.size)
        assertFalse(outcome.stopped)
        assertTrue(peak.get() in 2..3, "одновременно шло ${peak.get()} шагов")
        for (scenario in listOf("декан", "магистратура")) {
            val steps = started.filter { it.scenario == scenario }.map { it.step }
            assertEquals(steps.sorted(), steps, "шаги сценария «$scenario» идут по порядку")
        }
    }

    @Test
    fun `серия сбоев подряд останавливает прогон`() {
        val calls = AtomicInteger()
        val runner = LaneRunner<Item, String>(parallelism = 1, maxFailuresInRow = 3) { it == "OVERLOADED" }

        val outcome = runner.run(listOf(items), { _, _ -> }) { item ->
            calls.incrementAndGet()
            if (item.id >= 3) "OVERLOADED" else "ANSWERED"
        }

        assertTrue(outcome.stopped)
        assertEquals(5, calls.get(), "два ответа и три сбоя, дальше прогон не идёт")
    }

    @Test
    fun `отдельные сбои между ответами прогон не останавливают`() {
        // Сбоев всего два (вопросы 3 и 6), порог три: при любом порядке завершения серия до порога не дойдёт.
        val runner = LaneRunner<Item, String>(parallelism = 2, maxFailuresInRow = 3) { it == "OVERLOADED" }

        val outcome = runner.run(LaneRunner.lanesOf(items, { it.scenario }, { it.step }), { _, _ -> }) { item ->
            if (item.id % 3 == 0) "OVERLOADED" else "ANSWERED"
        }

        assertFalse(outcome.stopped)
        assertEquals(items.size, outcome.results.size)
    }
}
