package shuman.bsu.famcs.rag.assistant.jobs

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import shuman.bsu.famcs.rag.api.QuestionInbox
import shuman.bsu.famcs.rag.api.model.AnswerStatus
import shuman.bsu.famcs.rag.api.model.RagReply
import shuman.bsu.famcs.rag.api.model.RagRequest
import shuman.bsu.famcs.rag.api.model.RejectionReason
import shuman.bsu.famcs.rag.assistant.configuration.properties.BotMessagesProperties
import shuman.bsu.famcs.rag.assistant.jobs.repository.jdbc.JobStore
import shuman.bsu.famcs.rag.assistant.limit.model.Admission
import shuman.bsu.famcs.rag.assistant.limit.service.RequestLimiter
import shuman.bsu.famcs.rag.assistant.pipeline.model.Precheck
import shuman.bsu.famcs.rag.assistant.pipeline.service.Prechecks
import shuman.bsu.famcs.rag.assistant.pipeline.service.denied

@Service
class DurableQuestionInbox(
    private val store: JobStore,
    private val checks: Prechecks,
    private val limits: RequestLimiter,
    private val messages: BotMessagesProperties,
    private val meters: MeterRegistry,
) : QuestionInbox {
    override suspend fun submit(request: RagRequest): RagReply? {
        if (store.duplicate(request.updateId.value)) return RagReply.silent(RejectionReason.DUPLICATE)
        val checked = checks.check(request, registerUpdate = false)
        if (checked is Precheck.Rejected) return store.admit(request, null, checked.reply)
        if (store.busy(request.userId)) return store.admit(request, null, RagReply(AnswerStatus.RATE_LIMITED, messages.busy))
        val question = (checked as Precheck.Accepted).question
        val result = when (val admission = limits.withAdmission(request.userId) { store.admit(request, question, null) }) {
            is Admission.Completed -> admission.value
            is Admission.Denied -> store.admit(request, null, messages.denied(admission.denial))
        }
        if (result == null) meters.counter("bot.jobs.accepted").increment()
        return result
    }
}
