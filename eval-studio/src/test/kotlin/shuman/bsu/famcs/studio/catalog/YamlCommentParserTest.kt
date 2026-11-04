package shuman.bsu.famcs.studio.catalog

import org.junit.jupiter.api.Test
import shuman.bsu.famcs.studio.catalog.service.EnvironmentNames
import shuman.bsu.famcs.studio.catalog.service.YamlCommentParser
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YamlCommentParserTest {
    private val yaml =
        """
        bot:
          knowledge:
            reranker:
              # Сколько разделов уходит в промпт.
              # Было 3.
              top-n: 10  # в конце строки комментарий не нужен
            ranking:
              # Типы страниц для третьего поиска.
              current-excluded-types: [HISTORY, LIST]
              type-weights:
                LIST: 0.25
          rag:
            # Другие фразы отказа.
            extra-no-info-markers:
              - "не нашёл в документах"
              - "в разделах нет"
          llm:
            roles:
              generator:
                chain:
                  - { provider: qwen, model: "${'$'}{QWEN_MODEL:qwen3.8-flash}" }
            providers:
              qwen:
                request-body:
                  "[enable_thinking]": "false"
        """.trimIndent()

    private val params = YamlCommentParser().parse(yaml, "base").associateBy { it.key }

    @Test
    fun `ключ получает полный путь, значение и подпись из комментариев над ним`() {
        val topN = params.getValue("bot.knowledge.reranker.top-n")

        assertEquals("10", topN.value)
        assertEquals("Сколько разделов уходит в промпт. Было 3.", topN.description)
        assertTrue(topN.overridable)
    }

    @Test
    fun `списки скаляров — одно значение через запятую, списки объектов не переопределяются`() {
        assertEquals("[HISTORY, LIST]", params.getValue("bot.knowledge.ranking.current-excluded-types").value)
        assertEquals("не нашёл в документах,в разделах нет", params.getValue("bot.rag.extra-no-info-markers").value)
        assertEquals("Другие фразы отказа.", params.getValue("bot.rag.extra-no-info-markers").description)
        assertFalse(params.getValue("bot.llm.roles.generator.chain").overridable)
        assertEquals("0.25", params.getValue("bot.knowledge.ranking.type-weights.LIST").value)
    }

    @Test
    fun `ключ-словарь в скобках не переопределяется`() {
        assertFalse(params.getValue("bot.llm.providers.qwen.request-body.[enable_thinking]").overridable)
    }

    @Test
    fun `имя переменной окружения по правилам Spring`() {
        assertEquals("BOT_KNOWLEDGE_RERANKER_TOPN", EnvironmentNames.of("bot.knowledge.reranker.top-n"))
        assertEquals("BOT_LLM_ROLES_GENERATOR_CHAIN_0_MODEL", EnvironmentNames.of("bot.llm.roles.generator.chain[0].model"))
    }
}
