package shuman.bsu.famcs.studio.configuration.properties

import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.nio.file.Path

/**
 * Настройки студии (`studio` в application.yaml). Каждое значение подписано в application.yaml.
 *
 * @property ragDir папка проекта бота: оттуда запускаются Docker и проверки, там лежит `application.yaml`.
 * @property runsDir папка прогонов.
 * @property legacyDir папка старых прогонов (`out/`) для импорта.
 * @property defaults значения конструктора по умолчанию.
 * @property prices цены моделей, доллары за миллион токенов.
 * @property estimates допущения для оценки стоимости и времени, пока нет прошлых прогонов.
 * @property pollInterval как часто исполнитель читает прогресс проверок.
 */
@Validated
@ConfigurationProperties("studio")
data class StudioProperties(
    @field:NotBlank val ragDir: String,
    @field:NotBlank val runsDir: String,
    @field:NotBlank val legacyDir: String,
    @field:Valid val defaults: Defaults,
    val prices: Map<String, Price> = emptyMap(),
    @field:Valid val estimates: Estimates,
    val pollInterval: java.time.Duration,
) {
    /** Папка бота абсолютным путём. Строка, а не Path в свойствах: Spring читает относительный путь как ресурс и теряет «..». */
    val ragPath: Path get() = Path.of(ragDir).toAbsolutePath().normalize()

    /** Папка прогонов абсолютным путём. */
    val runsPath: Path get() = Path.of(runsDir).toAbsolutePath().normalize()

    /** Папка старых прогонов абсолютным путём. */
    val legacyPath: Path get() = Path.of(legacyDir).toAbsolutePath().normalize()

    /** Значения конструктора по умолчанию. */
    data class Defaults(
        @field:NotBlank val profile: String,
        @field:NotBlank val answerModel: String,
        @field:NotBlank val fastModel: String,
        @field:NotBlank val judgeModel: String,
        @field:Positive val parallelism: Int,
        /** Модели для выбора в конструкторе (можно ввести и любую другую). */
        val models: List<String> = emptyList(),
    )

    /** Цена модели за миллион токенов. */
    data class Price(
        val input: Double,
        val output: Double,
    )

    /** Допущения для оценок, пока нет прошлых прогонов с теми же настройками. */
    data class Estimates(
        @field:Positive val questions: Int,
        @field:Positive val tokensInPerQuestion: Int,
        @field:Min(0) val tokensOutPerQuestion: Int,
        @field:Positive val judgeTokensInPerAnswer: Int,
        @field:Min(0) val judgeTokensOutPerAnswer: Int,
        /** При скольких разделах в промпте получено [tokensInPerQuestion] (столько же — у импортированных прогонов без снимка). */
        @field:Positive val sectionsAtDefault: Int,
        /** Ожидаемая длительность этапа в секундах по названию этапа (`COLLECT`, `JUDGE` и т.д.). */
        val stageSeconds: Map<String, Long> = emptyMap(),
    )
}
