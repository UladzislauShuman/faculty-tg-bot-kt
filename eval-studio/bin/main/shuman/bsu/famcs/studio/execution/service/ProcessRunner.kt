package shuman.bsu.famcs.studio.execution.service

import shuman.bsu.famcs.studio.execution.model.ProcessResult
import java.nio.file.Path

/** Запуск внешних команд (Docker, Gradle, скрипты бота). Выделен интерфейсом, чтобы исполнитель проверялся без настоящих команд. */
interface ProcessRunner {
    /**
     * Запускает команду и ждёт её окончания; вывод пишется в журнал.
     *
     * @param command команда и аргументы.
     * @param workDir рабочая папка.
     * @param environment добавочные переменные окружения.
     * @param log файл журнала (дописывается).
     */
    suspend fun run(
        command: List<String>,
        workDir: Path,
        environment: Map<String, String>,
        log: Path,
    ): ProcessResult

    /** Останавливает текущую команду вместе с дочерними процессами (Gradle запускает свои). */
    fun cancelCurrent()
}
