package shuman.bsu.famcs.loadtest.configuration

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import java.time.Duration
import kotlin.time.toJavaDuration

/**
 * Читает длительности в записи Kotlin (`30s`, `5m`, `1h 30m`), а не ISO-8601 (`PT5M`):
 * так конфиг читается глазами, как `application.yaml` бота.
 */
class DurationTextDeserializer : StdDeserializer<Duration>(Duration::class.java) {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Duration = kotlin.time.Duration
        .parse(parser.text.trim())
        .toJavaDuration()
}
