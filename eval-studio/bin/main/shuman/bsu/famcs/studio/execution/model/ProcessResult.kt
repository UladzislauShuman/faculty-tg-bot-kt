package shuman.bsu.famcs.studio.execution.model

/**
 * Итог внешней команды.
 *
 * @property exitCode код завершения; не 0 — ошибка.
 * @property output последние строки вывода (для сообщения об ошибке и разбора проверки моделей).
 * @property cancelled команда остановлена человеком.
 */
data class ProcessResult(
    val exitCode: Int,
    val output: List<String>,
    val cancelled: Boolean = false,
)
