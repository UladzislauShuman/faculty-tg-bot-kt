package shuman.bsu.famcs.rag.assistant.configuration.properties

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("bot.jobs")
data class JobProperties(
    @field:Positive val capacity: Int,
    @field:Positive val processors: Int,
    @field:Positive val senders: Int,
    @field:Positive val attempts: Int,
    val retryDelay: Duration,
    val pollInterval: Duration,
    val lease: Duration,
) {
    init {
        require(listOf(retryDelay, pollInterval, lease).all { it.toMillis() > 0 })
    }
}
