package shuman.bsu.famcs.rag.assistant.jobs

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import shuman.bsu.famcs.rag.api.AnswerDelivery
import shuman.bsu.famcs.rag.api.DeliveryBlocked
import shuman.bsu.famcs.rag.api.DeliveryRetry
import shuman.bsu.famcs.rag.assistant.configuration.properties.JobProperties
import shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc.JobStore
import shuman.bsu.famcs.rag.platform.runtime.ApplicationScope
import java.time.Clock
import java.time.Duration
import kotlin.time.toKotlinDuration

private val log = KotlinLogging.logger {}

@Component
@ConditionalOnExpression("\${bot.telegram.enabled:false} or \${bot.jobs.mock-delivery:false}")
class JobWorkers(
    private val store: JobStore,
    private val processor: JobProcessor,
    private val sender: AnswerDelivery,
    private val settings: JobProperties,
    private val scope: ApplicationScope,
    private val meters: MeterRegistry,
    private val clock: Clock,
) : SmartLifecycle {
    private var workers: Job? = null

    override fun start() {
        workers = scope.launch {
            launch { consume("process", settings.processors) { job -> sender.duringProcessing(job.chat) { processor.process(job) } } }
            launch { consume("deliver", settings.senders, ::deliver) }
        }
    }

    private suspend fun consume(stage: String, concurrency: Int, work: suspend (QuestionJob) -> Unit) = supervisorScope {
        val slots = Semaphore(concurrency)
        while (true) {
            val available = slots.availablePermits
            try {
                if (available > 0) {
                    for (job in store.claim(stage, available)) {
                        slots.acquire()
                        launch {
                            try {
                                work(job)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: DeliveryRetry) {
                                store.retry(job, stage, e.after)
                            } catch (e: DeliveryBlocked) {
                                if (store.advance(job, 0, true)) meters.counter("bot.jobs.failed", "stage", "deliver").increment()
                            } catch (e: Exception) {
                                log.warn { "Ошибка этапа $stage: ${e.javaClass.simpleName}" }
                                store.retry(job, stage, settings.retryDelay)
                            } finally {
                                slots.release()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn { "Очередь $stage временно недоступна: ${e.javaClass.simpleName}" }
            }
            delay(settings.pollInterval.toMillis())
        }
    }

    private suspend fun deliver(job: QuestionJob) {
        if (job.attempt > settings.attempts) {
            if (store.advance(job, 0, true)) meters.counter("bot.jobs.failed", "stage", "deliver").increment()
            return
        }
        withTimeoutOrNull(settings.lease.toKotlinDuration()) {
            while (true) {
                val reply = store.delivery(job) ?: break
                val last = sender.sendPart(job.chat, reply.text, reply.answerId, reply.part)
                if (!store.advance(job, reply.part, last)) break
                if (last) {
                    if (reply.answerId == null) {
                        meters.counter("bot.jobs.failure.notice").increment()
                    } else {
                        meters.counter("bot.jobs.delivered").increment()
                        meters.timer("bot.jobs.latency").record(Duration.between(job.accepted, clock.instant()))
                    }
                    break
                }
            }
        }
    }

    override fun stop() {
        runBlocking { workers?.cancelAndJoin() }
    }

    override fun isRunning() = workers?.isActive == true
}
