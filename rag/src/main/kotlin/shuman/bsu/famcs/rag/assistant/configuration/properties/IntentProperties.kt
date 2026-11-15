package shuman.bsu.famcs.rag.assistant.configuration.properties

import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.DecimalMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/** Настройки классификатора (`bot.intent`). */
@Validated
@ConfigurationProperties("bot.intent")
data class IntentProperties(
    val mode: Mode,
    /** Шаги каскада (режим `CASCADE`). */
    @field:Valid val cascade: Cascade = Cascade(),
) {
    enum class Mode {
        /** Классификатор выключен: все вопросы идут в RAG, как в базовой версии. */
        OFF,

        /** Ветку выбирает модель с ролью CLASSIFIER; чистые приветствия определяются правилом без вызова модели. */
        LLM,

        /** Каскад: правила → семантический роутер → модель → проба поиском после GENERAL. Шаги включаются по отдельности. */
        CASCADE,
    }

    /** Шаги каскада. Модель включена всегда: она решает всё, что не решили дешёвые шаги. */
    data class Cascade(
        /** Правила по словам (`intent-rules.yaml`): приветствия, расписание, слова о факультете. */
        val rulesEnabled: Boolean = true,
        /** Файл правил в ресурсах. */
        val rulesLocation: String = "intent-rules.yaml",
        @field:Valid val router: Router = Router(),
        @field:Valid val probe: Probe = Probe(),
    )

    /** Семантический роутер: сравнение запроса с примерами веток. */
    data class Router(
        val enabled: Boolean = false,
        /** Файл примеров в ресурсах. */
        val location: String = "intent-examples.yaml",
        /** Наименьшее косинусное сходство с ближайшим примером, 0–1. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val minSimilarity: Double = 0.75,
        /** На сколько ближайшая ветка должна обгонять следующую, 0–1. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val minMargin: Double = 0.05,
    )

    /** Проба поиском после того, как модель назвала вопрос общим. */
    data class Probe(
        val enabled: Boolean = false,
        /** Оценка реранкера лучшего раздела, с которой вопрос возвращается в RAG, 0–1. */
        @field:DecimalMin("0.0") @field:DecimalMax("1.0") val minRelevance: Double = 0.5,
    )
}
