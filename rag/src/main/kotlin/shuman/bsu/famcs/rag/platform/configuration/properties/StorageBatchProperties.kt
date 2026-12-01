package shuman.bsu.famcs.rag.platform.configuration.properties

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/** Общий переключатель пакетного поиска и записи журнала. */
@Validated
@ConfigurationProperties("bot.storage-batch")
data class StorageBatchProperties(
    val enabled: Boolean,
    @field:Min(2) @field:Max(128) val maxSize: Int,
    @field:Min(1) val maxWaitMs: Long,
    @field:Min(1) @field:Max(128) val maxInFlight: Int,
)
