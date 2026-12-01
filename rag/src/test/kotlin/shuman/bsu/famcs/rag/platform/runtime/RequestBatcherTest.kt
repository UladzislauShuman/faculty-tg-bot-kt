package shuman.bsu.famcs.rag.platform.runtime

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import shuman.bsu.famcs.rag.platform.configuration.properties.StorageBatchProperties
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RequestBatcherTest {
    private val settings = StorageBatchProperties(enabled = true, maxSize = 2, maxWaitMs = 25, maxInFlight = 2)

    @Test
    fun `пакет сохраняет соответствие запросов и ответов а одиночный запрос доходит по таймеру`() = runTest {
        SimpleMeterRegistry().let { meters ->
            val sizes = meters.summary("batch.size")
            val batches = mutableListOf<List<Int>>()
            RequestBatcher<Int, String>(backgroundScope, settings, sizes) { inputs ->
                batches += inputs
                inputs.map { "ответ $it" }
            }.use { batcher ->
                val first = async { batcher.submit(17) }
                val second = async { batcher.submit(23) }
                assertEquals("ответ 17", first.await())
                assertEquals("ответ 23", second.await())
                assertEquals("ответ 31", batcher.submit(31))
            }
            assertEquals(listOf(listOf(17, 23), listOf(31)), batches)
            assertEquals(2L, sizes.count())
        }
    }

    @Test
    fun `сбой пакета возвращается вызывающему и следующий пакет выполняется`() = runTest {
        SimpleMeterRegistry().let { meters ->
            RequestBatcher<Int, Int>(backgroundScope, settings, meters.summary("batch.size")) { inputs ->
                check(0 !in inputs)
                inputs
            }.use { batcher ->
                assertFailsWith<IllegalStateException> { batcher.submit(0) }
                assertEquals(1, batcher.submit(1))
            }
        }
    }
}
