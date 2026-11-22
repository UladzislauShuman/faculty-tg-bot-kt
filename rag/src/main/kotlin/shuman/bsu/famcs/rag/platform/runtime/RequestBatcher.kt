package shuman.bsu.famcs.rag.platform.runtime

import io.micrometer.core.instrument.DistributionSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import shuman.bsu.famcs.rag.platform.configuration.properties.StorageBatchProperties
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Собирает короткие пакеты и возвращает каждому вызывающему его результат. */
class RequestBatcher<I, O>(
    scope: CoroutineScope,
    private val settings: StorageBatchProperties,
    private val sizes: DistributionSummary,
    private val execute: suspend (List<I>) -> List<O>,
) : AutoCloseable {
    private class Request<I, O>(val input: I, val result: CompletableDeferred<O> = CompletableDeferred())

    private val closed = CancellationException("Обработчик пакетов остановлен")
    private val queue = Channel<Request<I, O>>(settings.maxSize * settings.maxInFlight) { it.result.cancel(closed) }
    private val permits = Semaphore(settings.maxInFlight)
    private val collector = scope.launch {
        coroutineScope {
            for (first in queue) {
                val pending = mutableListOf(first)
                try {
                    collect(pending)
                    permits.acquire()
                } catch (error: CancellationException) {
                    pending.forEach { it.result.cancel(error) }
                    throw error
                }
                launch { dispatch(pending) }.invokeOnCompletion { error ->
                    if (error != null) pending.forEach { it.result.completeExceptionally(error) }
                    permits.release()
                }
            }
        }
    }.also { it.invokeOnCompletion { queue.cancel(closed) } }

    /** При отмене вызывающего его запрос можно отбросить до отправки пакета. */
    suspend fun submit(input: I): O {
        val request = Request<I, O>(input)
        try {
            queue.send(request)
            return request.result.await()
        } finally {
            request.result.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun collect(pending: MutableList<Request<I, O>>) {
        val deadline = TimeSource.Monotonic.markNow() + settings.maxWaitMs.milliseconds
        while (pending.size < settings.maxSize) {
            val remainingMs = (-deadline.elapsedNow()).inWholeMilliseconds
            if (remainingMs <= 0) break
            val next = select<Request<I, O>?> {
                queue.onReceiveCatching { it.getOrNull() }
                onTimeout(remainingMs) { null }
            } ?: break
            pending.add(next)
        }
    }

    private suspend fun dispatch(pending: List<Request<I, O>>) {
        val active = pending.filter { it.result.isActive }
        if (active.isEmpty()) return
        try {
            sizes.record(active.size.toDouble())
            val results = execute(active.map { it.input })
            check(results.size == active.size) { "Число результатов не совпало с размером пакета" }
            active.zip(results).forEach { (request, result) -> request.result.complete(result) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            active.forEach { it.result.completeExceptionally(error) }
        }
    }

    override fun close() {
        queue.cancel(closed)
        collector.cancel(closed)
    }
}
