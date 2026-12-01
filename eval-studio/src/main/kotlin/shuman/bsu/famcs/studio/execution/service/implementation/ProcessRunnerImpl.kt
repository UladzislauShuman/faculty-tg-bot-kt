package shuman.bsu.famcs.studio.execution.service.implementation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import shuman.bsu.famcs.studio.execution.model.ProcessResult
import shuman.bsu.famcs.studio.execution.service.ProcessRunner
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Запуск команд через [ProcessBuilder]: вывод построчно в журнал этапа, последние строки — в итог.
 * Одновременно идёт одна команда (прогоны строго по очереди), поэтому текущий процесс хранится в одном поле.
 */
class ProcessRunnerImpl : ProcessRunner {
    private val current = AtomicReference<Process?>(null)
    private val cancelled = AtomicBoolean(false)

    override suspend fun run(
        command: List<String>,
        workDir: Path,
        environment: Map<String, String>,
        log: Path,
    ): ProcessResult = runInterruptible(Dispatchers.IO) {
        cancelled.set(false)
        Files.createDirectories(log.parent)
        Files.writeString(log, "$ ${command.joinToString(" ")}\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        val process = ProcessBuilder(command)
            .directory(workDir.toFile())
            .redirectErrorStream(true)
            .apply { environment().putAll(environment) }
            .start()
        current.set(process)
        val tail = ArrayDeque<String>()
        Files.newBufferedWriter(log, StandardOpenOption.APPEND).use { writer ->
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    writer.write(line)
                    writer.newLine()
                    writer.flush()
                    tail.addLast(line)
                    if (tail.size > TAIL) tail.removeFirst()
                }
            }
        }
        val code = process.waitFor()
        current.set(null)
        ProcessResult(code, tail.toList(), cancelled.get())
    }

    override fun cancelCurrent() {
        val process = current.get() ?: return
        cancelled.set(true)
        process.descendants().forEach { it.destroy() }
        process.destroy()
    }

    private companion object {
        /** Сколько последних строк вывода хранится в итоге. */
        const val TAIL = 60
    }
}
