package shuman.bsu.famcs.llmstub.completion.model

/** Роль бота, от которой пришёл запрос. От неё зависят задержка и вид ответа. */
enum class StubRole {
    CLASSIFIER,
    REWRITER,
    SUMMARIZER,
    GENERATOR,
    CHAT,
}
