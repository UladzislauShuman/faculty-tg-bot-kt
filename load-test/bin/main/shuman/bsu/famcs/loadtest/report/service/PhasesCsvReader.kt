package shuman.bsu.famcs.loadtest.report.service

import shuman.bsu.famcs.loadtest.report.model.PhaseRow
import java.nio.file.Files
import java.nio.file.Path

/** Читает `phases.csv`, который пишет [SummaryWriter]. Подпись отрезка в кавычках и может содержать запятую. */
class PhasesCsvReader {
    /** Строки отрезков прогона по порядку. */
    fun read(file: Path): List<PhaseRow> {
        val lines = Files.readAllLines(file).filter { it.isNotBlank() }
        val header = lines.first().split(',')
        return lines.drop(1).map { line ->
            val cells = header.zip(split(line)).toMap()
            PhaseRow(
                load = cells.getValue("load").toDouble(),
                throughputPerMinute = cells.getValue("throughput_per_min").toDouble(),
                p50Ms = cells["p50_ms"]?.toLongOrNull(),
                p95Ms = cells["p95_ms"]?.toLongOrNull(),
                overloadedShare = cells.getValue("overloaded_share").toDouble(),
            )
        }
    }

    /** Разбивает строку CSV по запятым вне кавычек; удвоенная кавычка внутри — сама кавычка. */
    internal fun split(line: String): List<String> {
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && quoted && line.getOrNull(i + 1) == '"' -> cell.append('"').also { i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> cells += cell.toString().also { cell.clear() }
                else -> cell.append(c)
            }
            i++
        }
        cells += cell.toString()
        return cells
    }
}
