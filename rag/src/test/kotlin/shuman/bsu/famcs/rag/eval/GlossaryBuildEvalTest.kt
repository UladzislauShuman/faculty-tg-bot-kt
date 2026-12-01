package shuman.bsu.famcs.rag.eval

import io.qdrant.client.WithPayloadSelectorFactory
import io.qdrant.client.grpc.Common.PointId
import io.qdrant.client.grpc.Points.ScrollPoints
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.Yaml
import shuman.bsu.famcs.rag.knowledge.configuration.KnowledgeConfiguration
import shuman.bsu.famcs.rag.knowledge.glossary.AbbreviationExtractor
import shuman.bsu.famcs.rag.knowledge.glossary.GlossaryBuilder
import shuman.bsu.famcs.rag.knowledge.sparse.implementation.RussianTextAnalyzer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/**
 * Сборка кандидатов словаря сокращений по всем разделам индекса (Qdrant). Модели не вызываются: только правила и подсчёт страниц.
 *
 * Результат — `build/reports/eval/glossary_candidates.yaml` для просмотра человеком: строки с верной полной формой переносятся
 * в `src/main/resources/glossary.yaml` (полную форму привести к именительному падежу). Нужен запущенный Qdrant с индексом.
 * Запуск: `./gradlew evalTest --tests '*GlossaryBuildEvalTest'`.
 */
@Tag("eval")
class GlossaryBuildEvalTest {
    @Test
    fun `кандидаты словаря сокращений по страницам индекса`() {
        val properties = EvalConfig.knowledge()
        val pages = KnowledgeConfiguration().qdrantClient(properties).use { client ->
            val texts = mutableMapOf<String, MutableSet<String>>()
            var offset: PointId? = null
            do {
                val request = ScrollPoints
                    .newBuilder()
                    .setCollectionName(properties.qdrant.collectionAlias)
                    .setLimit(SCROLL_PAGE)
                    .setWithPayload(WithPayloadSelectorFactory.include(listOf("source", "parent_text")))
                    .apply { offset?.let { setOffset(it) } }
                    .build()
                val page = client.scrollAsync(request).get(SCROLL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                page.resultList.forEach { point ->
                    val url = point.payloadMap["source"]?.stringValue.orEmpty()
                    val text = point.payloadMap["parent_text"]?.stringValue.orEmpty()
                    texts.getOrPut(url) { mutableSetOf() } += text
                }
                println("Чтение разделов: страниц ${texts.size}")
                offset = if (page.hasNextPageOffset()) page.nextPageOffset else null
            } while (offset != null)
            texts.mapValues { (_, sections) -> sections.joinToString("\n\n") }
        }

        val extractor = AbbreviationExtractor()
        val candidates = pages.flatMap { (url, text) -> extractor.extract(url, text) }
        val shortPages = candidates.map { it.short }.distinct().associateWith { short ->
            val word = Regex("(?<![A-Za-zА-Яа-яЁё])${Regex.escape(short)}(?![A-Za-zА-Яа-яЁё])")
            pages.values.count { word.containsMatchIn(it) }
        }
        val rows = GlossaryBuilder(RussianTextAnalyzer(properties.sparse.maxTokenLength)).build(candidates, shortPages, pages.size)

        val out = Path.of("build/reports/eval/glossary_candidates.yaml")
        Files.createDirectories(out.parent)
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isAllowUnicode = true
            width = YAML_WIDTH
        }
        val yaml = Yaml(options).dump(
            rows.map {
                linkedMapOf(
                    "short" to it.short,
                    "full" to it.full,
                    "pages" to it.pages,
                    "patterns" to it.patterns.joinToString(","),
                    "shortPages" to it.shortPages,
                    "everywhere" to it.everywhere,
                    "ambiguous" to it.ambiguous,
                    "examples" to it.examples,
                )
            },
        )
        Files.writeString(out, "# Кандидаты словаря: страниц ${pages.size}, пар ${candidates.size}, строк ${rows.size}\n$yaml")
        println(
            "Словарь: страниц ${pages.size}, пар ${candidates.size}, строк ${rows.size}, многозначных ${rows.count {
                it.ambiguous
            }} → $out",
        )
        assertTrue(pages.isNotEmpty())
    }

    private companion object {
        const val SCROLL_PAGE = 500
        const val SCROLL_TIMEOUT_SECONDS = 60L
        const val YAML_WIDTH = 160
    }
}
