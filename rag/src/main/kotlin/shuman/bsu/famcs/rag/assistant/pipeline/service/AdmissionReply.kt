package shuman.bsu.famcs.rag.assistant.pipeline.service

import shuman.bsu.famcs.rag.api.model.AnswerStatus
import shuman.bsu.famcs.rag.api.model.RagReply
import shuman.bsu.famcs.rag.assistant.configuration.properties.BotMessagesProperties
import shuman.bsu.famcs.rag.assistant.limit.model.Denial
import shuman.bsu.famcs.rag.platform.text.Templates

internal fun BotMessagesProperties.denied(denial: Denial): RagReply = when (denial) {
    Denial.Busy -> {
        RagReply(AnswerStatus.RATE_LIMITED, this.busy)
    }

    is Denial.MinuteLimit -> {
        RagReply(
            AnswerStatus.RATE_LIMITED,
            Templates.fill(
                this.rateLimitedMinute,
                "seconds" to denial.retryAfter.seconds.toString(),
            ),
        )
    }

    is Denial.DayLimit -> {
        RagReply(AnswerStatus.RATE_LIMITED, Templates.fill(this.rateLimitedDay, "limit" to denial.limit.toString()))
    }

    Denial.SystemBudget -> {
        RagReply(AnswerStatus.OVERLOADED, this.budgetExhausted)
    }
}
