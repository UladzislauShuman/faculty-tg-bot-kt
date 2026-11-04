package shuman.bsu.famcs.rag.eval

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.time.TimeSource

/**
 * Строка прогресса долгой проверки в консоль: время, этап, «N из M», процент, прошедшее время и оценка остатка.
 * По ней видно, идёт ли прогон и сколько ждать (консоль теста выводится Gradle, см. `testLogging` в `build.gradle.kts`).
 * Если задан `-Peval.events=файл`, каждый шаг ещё дописывается строкой JSON в этот файл: по нему студия прогонов рисует прогресс.
 *
 * @property stage название этапа в строке («Судья», «Сбор ответов»).
 * @property total сколько шагов всего.
 * @property every через сколько шагов писать строку; первая и последняя пишутся всегда.
 */
class EvalProgress(
    private val stage: String,
    private val total: Int,
    private val every: Int = DEFAULT_EVERY,
) {
    private val started = TimeSource.Monotonic.markNow()
    private var done = 0
    private val events: Path? = System.getProperty("eval.events")?.let(Path::of)

    init {
        println("${now()} $stage: начало, шагов $total")
        event(0, 0, null)
    }

    /**
     * Отмечает выполненный шаг.
     *
     * @param note добавка к строке (например, текущая доля верных ответов); вычисляется только когда строка пишется.
     */
    fun step(note: () -> String = { "" }) {
        done++
        val elapsed = started.elapsedNow().inWholeSeconds
        val remaining = if (done == 0) 0 else elapsed * (total - done) / done
        event(elapsed, remaining, null)
        if (done != 1 && done != total && done % every != 0) return
        val extra = note().let { if (it.isBlank()) "" else "; $it" }
        println(
            "${now()} $stage: $done из $total (${100 * done / total.coerceAtLeast(1)}%), прошло ${minutes(elapsed)}, " +
                "осталось ≈ ${minutes(remaining)}$extra",
        )
    }

    /** Пишет итоговую строку этапа. */
    fun finish(note: String = "") {
        println("${now()} $stage: готово за ${minutes(started.elapsedNow().inWholeSeconds)}${if (note.isBlank()) "" else "; $note"}")
        event(started.elapsedNow().inWholeSeconds, 0, note.ifBlank { "готово" })
    }

    /**
     * Строка JSON в файл событий студии: этап, сделано, всего, прошло и осталось (секунды), заметка. Без файла ничего не делает.
     * Пишется под блокировкой класса: шаги могут идти из нескольких потоков.
     */
    private fun event(
        elapsed: Long,
        remaining: Long,
        note: String?,
    ) {
        val file = events ?: return
        val line = buildString {
            append("{\"time\":\"").append(Instant.now()).append("\",\"stage\":\"").append(escape(stage))
            append("\",\"done\":").append(done).append(",\"total\":").append(total)
            append(",\"elapsedSec\":").append(elapsed).append(",\"remainingSec\":").append(remaining)
            note?.let { append(",\"note\":\"").append(escape(it)).append('"') }
            append("}\n")
        }
        synchronized(EvalProgress::class.java) {
            Files.createDirectories(file.toAbsolutePath().parent)
            Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }

    /** Экранирование строки для JSON: кавычки, обратная косая черта, переводы строк. */
    private fun escape(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")

    private fun minutes(seconds: Long) = "${seconds / 60} мин ${seconds % 60} с"

    private fun now() = "[${LocalTime.now().format(TIME)}]"

    private companion object {
        const val DEFAULT_EVERY = 10
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
