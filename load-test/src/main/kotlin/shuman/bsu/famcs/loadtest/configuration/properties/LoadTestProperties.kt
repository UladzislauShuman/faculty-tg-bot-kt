package shuman.bsu.famcs.loadtest.configuration.properties

import java.time.Duration

/**
 * Параметры нагрузочного теста из `load-test.yaml`. Подписи к значениям — в самом файле.
 *
 * @property target адрес бота и ключ.
 * @property questions наборы вопросов.
 * @property users выдача Telegram ID виртуальным пользователям.
 * @property warmup разогрев перед замером.
 * @property sampling сбор метрик во время прогона.
 * @property output папка прогонов.
 * @property scenarios параметры сценариев.
 */
data class LoadTestProperties(
    val target: Target,
    val questions: Questions,
    val users: Users,
    val warmup: Warmup,
    val sampling: Sampling,
    val output: Output,
    val scenarios: Scenarios,
) {
    /** Бот под нагрузкой. */
    data class Target(
        val baseUrl: String,
        val apiKeyEnv: String,
        val trace: Boolean,
        val requestTimeout: Duration,
    )

    /** Наборы вопросов (пути от папки load-test). */
    data class Questions(
        val files: List<String>,
        val seed: Long,
    )

    /** Первый Telegram ID прогона = время старта в мс × [idMultiplier]. */
    data class Users(
        val idMultiplier: Long,
    )

    /** Вопросы разогрева, не входят в замер. */
    data class Warmup(
        val questions: List<String>,
    )

    /** Что и как часто снимать во время прогона. */
    data class Sampling(
        val interval: Duration,
        val botMetricsUrl: String,
        val stubMetricsUrl: String,
        val metricPrefixes: List<String>,
        val containerPrefix: String,
        val progressInterval: Duration,
    )

    /** Папка прогонов. */
    data class Output(
        val dir: String,
    )

    /** Параметры всех сценариев. */
    data class Scenarios(
        val stairs: Stairs,
        val constant: Rate,
        val stress: Stress,
        val spike: Spike,
        val repeats: Repeats,
        val dialogs: Dialogs,
    )

    /** Ступени одновременных пользователей (закрытая модель). */
    data class Stairs(
        val levels: List<Int>,
        val levelDuration: Duration,
        val thinkTime: Duration,
    ) {
        init {
            require(levels.isNotEmpty() && levels.all { it > 0 }) { "stairs.levels: нужен непустой список положительных чисел" }
        }
    }

    /** Постоянный поток вопросов в секунду (открытая модель). */
    data class Rate(
        val rate: Double,
        val duration: Duration,
    )

    /** Поток выше ёмкости, затем слабый поток для восстановления. */
    data class Stress(
        val rate: Double,
        val duration: Duration,
        val recoveryRate: Double,
        val recoveryDuration: Duration,
    )

    /** Всплеск: [users] вопросов разом, затем слабый поток. */
    data class Spike(
        val users: Int,
        val afterRate: Double,
        val afterDuration: Duration,
    )

    /** Поток с долей повторяющихся вопросов. */
    data class Repeats(
        val rate: Double,
        val duration: Duration,
        val repeatShare: Double,
        val hotQuestions: Int,
    ) {
        init {
            require(repeatShare in 0.0..1.0) { "repeats.repeat-share: доля от 0 до 1, а сейчас $repeatShare" }
        }
    }

    /** Одновременные диалоги из [minSteps]–[maxSteps] вопросов. */
    data class Dialogs(
        val users: Int,
        val duration: Duration,
        val minSteps: Int,
        val maxSteps: Int,
    ) {
        init {
            require(minSteps in 1..maxSteps) { "dialogs: нужно 1 <= min-steps <= max-steps" }
        }
    }
}
