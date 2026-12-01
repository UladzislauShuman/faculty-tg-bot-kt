package shuman.bsu.famcs.llmstub.completion

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import kotlin.test.assertTrue

/**
 * Вход заглушки целиком: формат ответа OpenAI, роли по промптам бота, отказ 429 в формате Alibaba.
 * Задержки нулевые и лимит одного запроса в минуту на модель — заданы свойствами теста.
 */
@SpringBootTest(
    properties = [
        "stub.latency.classifier.max=0ms", "stub.latency.classifier.min=0ms",
        "stub.latency.rewriter.max=0ms", "stub.latency.rewriter.min=0ms",
        "stub.latency.generator.max=0ms", "stub.latency.generator.min=0ms",
        "stub.limits.enabled=true", "stub.limits.requests-per-minute=1",
        "stub.reply.answer-chars=400",
    ],
)
@AutoConfigureMockMvc
class ChatCompletionControllerTest(
    @Autowired private val mvc: MockMvc,
) {
    /** Тело запроса бота: системный промпт и вопрос пользователя. */
    private fun body(
        model: String,
        system: String,
        user: String,
    ) = """{"model":"$model","temperature":0.1,"enable_thinking":false,
        "messages":[{"role":"system","content":"$system"},{"role":"user","content":"$user"}]}"""

    @Test
    fun `классификатор получает RAG, ответ в формате OpenAI с расходом токенов`() {
        mvc
            .post("/v1/chat/completions") {
                contentType = MediaType.APPLICATION_JSON
                content = body("m-classifier", "Ты классификатор намерений пользователя бота", "Кто декан?")
            }.andExpect {
                status { isOk() }
                jsonPath("$.object") { value("chat.completion") }
                jsonPath("$.choices[0].message.content") { value("RAG") }
                jsonPath("$.choices[0].finish_reason") { value("stop") }
                jsonPath("$.usage.prompt_tokens") { isNumber() }
                jsonPath("$.usage.total_tokens") { isNumber() }
            }
    }

    @Test
    fun `переписчик возвращает вопрос пользователя без изменений`() {
        mvc
            .post("/v1/chat/completions") {
                contentType = MediaType.APPLICATION_JSON
                content = body("m-rewriter", "Ты — помощник, оптимизирующий запросы для поиска.", "А какой там проходной балл?")
            }.andExpect {
                status { isOk() }
                jsonPath("$.choices[0].message.content") { value("А какой там проходной балл?") }
            }
    }

    @Test
    fun `ответ генератора не зациклен по правилу бота - хвост 80 знаков встречается меньше 4 раз`() {
        val text = mvc
            .post("/v1/chat/completions") {
                contentType = MediaType.APPLICATION_JSON
                content = body("m-generator", "РОЛЬ И НАЗНАЧЕНИЕ", "Кто декан?")
            }.andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)
            .substringAfter("\"content\":\"")
            .substringBefore("\"")
        val tail = text.takeLast(LOOP_WINDOW)
        val repeats = generateSequence(text.indexOf(tail)) { text.indexOf(tail, it + LOOP_WINDOW).takeIf { found -> found >= 0 } }.count()

        assertTrue(text.length >= ANSWER_CHARS, "длина ответа ${text.length}")
        assertTrue(repeats < LOOP_REPEATS, "хвост повторяется $repeats раз")
    }

    @Test
    fun `второй запрос к модели за минуту получает 429 limit_requests`() {
        repeat(2) { attempt ->
            mvc
                .post("/v1/chat/completions") {
                    contentType = MediaType.APPLICATION_JSON
                    content = body("m-limited", "РОЛЬ И НАЗНАЧЕНИЕ", "Вопрос")
                }.andExpect {
                    if (attempt == 0) {
                        status { isOk() }
                    } else {
                        status { isTooManyRequests() }
                        jsonPath("$.error.code") { value("limit_requests") }
                    }
                }
        }
    }

    private companion object {
        /** Правило бота bot.llm.reply-validation: окно хвоста и число повторов, при котором ответ считается зацикленным. */
        const val LOOP_WINDOW = 80
        const val LOOP_REPEATS = 4
        const val ANSWER_CHARS = 400
    }
}
