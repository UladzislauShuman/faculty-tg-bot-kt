package shuman.bsu.famcs.llmstub.configuration.properties

import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import shuman.bsu.famcs.llmstub.completion.model.StubRole
import java.time.Duration

/**
 * Настройки заглушки (`stub`): задержка по ролям, длина ответа, лимиты провайдера.
 * Подписи и значения — в `application.yaml` заглушки.
 *
 * @property markers по каким словам промпта узнаётся роль; роль без совпадений — [StubRole.CHAT].
 * @property latency задержка ответа по ролям.
 * @property reply длина ответа и пересчёт знаков в токены.
 * @property limits имитация лимитов провайдера.
 */
@Validated
@ConfigurationProperties("stub")
data class StubProperties(
    val markers: Map<StubRole, List<String>>,
    val latency: Latency,
    val reply: Reply,
    val limits: Limits,
) {
    /** Задержка ответа по ролям бота: случайная, равномерно от `min` до `max`. */
    data class Latency(
        val classifier: Range,
        val rewriter: Range,
        val summarizer: Range,
        val generator: Range,
        val chat: Range,
    )

    /** Отрезок задержки. */
    data class Range(
        val min: Duration,
        val max: Duration,
    ) {
        init {
            require(!min.isNegative && min <= max) { "Задержка: нужно 0 <= min <= max, а сейчас min=$min, max=$max" }
        }
    }

    /**
     * @property answerChars длина ответа генератора и чат-ветки в знаках.
     * @property charsPerToken знаков на токен: из него считаются токены запроса и ответа.
     */
    data class Reply(
        @field:Positive val answerChars: Int,
        @field:Positive val charsPerToken: Double,
    )

    /**
     * @property enabled включена ли имитация лимитов.
     * @property requestsPerMinute запросов в минуту на одну модель; 0 — без лимита.
     * @property tokensPerMinute токенов (вход + выход) в минуту на одну модель; 0 — без лимита.
     * @property window длина скользящего окна.
     */
    data class Limits(
        val enabled: Boolean,
        @field:PositiveOrZero val requestsPerMinute: Int,
        @field:PositiveOrZero val tokensPerMinute: Long,
        val window: Duration,
    )
}
