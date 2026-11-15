package shuman.bsu.famcs.loadtest.report

import shuman.bsu.famcs.loadtest.report.service.ChartWriter
import shuman.bsu.famcs.loadtest.report.service.PhasesCsvReader
import java.nio.file.Path

/**
 * Сводные графики нескольких прогонов на одной оси (для отчёта и защиты): время ответа и пропускная способность
 * от нагрузки. Запуск: `./gradlew compareRuns -Pcompare="<файл.html>;<подпись>=<папка прогона>;…"`.
 */
fun main(args: Array<String>) {
    require(args.size >= 2) { "Нужно: <файл.html> <подпись>=<папка прогона> …" }
    val output = Path.of(args[0])
    val runs = args.drop(1).associate { arg ->
        val (label, dir) = arg.split('=', limit = 2)
        label to PhasesCsvReader().read(Path.of(dir).resolve("phases.csv"))
    }
    ChartWriter().writeComparison(output, "Нагрузочный тест: сравнение прогонов", runs, TARGET_P95_MS)
    println("Графики: $output")
}

/** Цель p95 из M-3 (10 одновременных вопросов). */
private const val TARGET_P95_MS = 20_000L
