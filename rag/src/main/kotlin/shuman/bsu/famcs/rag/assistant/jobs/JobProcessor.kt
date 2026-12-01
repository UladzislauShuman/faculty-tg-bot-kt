package shuman.bsu.famcs.rag.assistant.jobs

import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.springframework.stereotype.Service
import shuman.bsu.famcs.rag.assistant.configuration.properties.JobProperties
import shuman.bsu.famcs.rag.assistant.configuration.properties.LimitProperties
import shuman.bsu.famcs.rag.assistant.configuration.properties.ReplyProperties
import shuman.bsu.famcs.rag.assistant.dialog.service.ContextManager
import shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc.JobResultRepository
import shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc.JobStore
import shuman.bsu.famcs.rag.assistant.pipeline.service.AnswerPipeline
import shuman.bsu.famcs.rag.assistant.pipeline.service.CostFooter
import shuman.bsu.famcs.rag.assistant.pipeline.service.ReplyAssembler
import shuman.bsu.famcs.rag.knowledge.rerank.exception.RerankerUnavailableException
import shuman.bsu.famcs.rag.llm.exception.LlmUnavailableException
import shuman.bsu.famcs.rag.llm.service.LlmUsageCollector
import shuman.bsu.famcs.rag.platform.metrics.timed
import shuman.bsu.famcs.rag.platform.notification.Alerts
import kotlin.time.toKotlinDuration

@Service
class JobProcessor(
    private val records: JobResultRepository,
    private val store: JobStore,
    private val pipeline: AnswerPipeline,
    private val assembler: ReplyAssembler,
    private val contexts: ContextManager,
    private val limits: LimitProperties,
    private val settings: JobProperties,
    private val meters: MeterRegistry,
    private val alerts: Alerts,
    reply: ReplyProperties,
) {
    private val footer = CostFooter(reply.cost)

    init {
        require(settings.lease > limits.queue.processingTimeout)
    }

    suspend fun process(job: QuestionJob) {
        val collector = LlmUsageCollector()
        val result = try {
            withTimeoutOrNull(limits.queue.processingTimeout.toKotlinDuration()) {
                withContext(collector) { pipeline.run(job.user, job.question) }
            }
        } catch (e: RerankerUnavailableException) {
            alerts.raise("reranker_unavailable", "Внешний реранкер недоступен")
            retry(job, "reranker_unavailable")
            return
        } catch (e: LlmUnavailableException) {
            alerts.raise("llm_unavailable", "Провайдеры моделей недоступны")
            retry(job, "llm_unavailable")
            return
        }
        if (result == null) {
            retry(job, "timeout")
            return
        }
        val output = result.output
        if (output.degraded) {
            retry(job, "llm_unavailable")
            return
        }
        val tokens = collector.total
        val text = assembler.assemble(output) + footer.render(tokens)?.let { "\n\n$it" }.orEmpty()
        val saved = meters.timed("bot.jobs.persist") { records.answer(job, text, tokens, result) }
        if (saved) {
            meters.counter("bot.jobs.prepared").increment()
            contexts.scheduleCompaction(result.context)
        }
    }

    /** Возвращает задание в выборку после паузы, сохраняя исходное время приёма. */
    private suspend fun retry(job: QuestionJob, reason: String) {
        if (store.retry(job, "process", settings.retryDelay)) {
            meters.counter("bot.jobs.retried", "reason", reason).increment()
        }
    }
}
