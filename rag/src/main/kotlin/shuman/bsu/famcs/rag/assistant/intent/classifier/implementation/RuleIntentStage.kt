package shuman.bsu.famcs.rag.assistant.intent.classifier.implementation

import shuman.bsu.famcs.rag.assistant.intent.classifier.GreetingMatcher
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentStage
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentRules

/**
 * Первый шаг каскада: выбор ветки по словам, без модели и без эмбеддингов.
 *
 * Порядок проверок: чистое приветствие → SMALLTALK, слова о расписании → SCHEDULE, слова о факультете → RAG.
 * Расписание проверяется раньше факультета: «расписание сессии ФПМИ» — вопрос о расписании, хотя в нём есть «ФПМИ».
 *
 * @property rules шаблоны слов.
 * @property greetings распознавание приветствий (те же правила, что в классификаторе-модели).
 */
class RuleIntentStage(
    private val rules: IntentRules,
    private val greetings: GreetingMatcher,
) : IntentStage {
    override suspend fun decide(query: String): Intent? = when {
        greetings.isGreeting(query) -> Intent.SMALLTALK
        rules.schedule.any { it.containsMatchIn(query) } -> Intent.SCHEDULE
        rules.rag.any { it.containsMatchIn(query) } -> Intent.RAG
        else -> null
    }
}
