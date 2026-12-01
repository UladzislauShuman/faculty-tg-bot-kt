package shuman.bsu.famcs.rag.assistant.intent.classifier.implementation

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentStage
import shuman.bsu.famcs.rag.assistant.intent.classifier.SearchProbe
import shuman.bsu.famcs.rag.assistant.intent.model.Intent

private val log = KotlinLogging.logger {}

/**
 * Каскад классификатора: правила → семантический роутер → модель → проба поиском, если модель назвала вопрос общим.
 *
 * Шаги идут от дешёвого к дорогому, порядок записан здесь явно, сверху вниз. Выключенный шаг передаётся как `null`.
 * Проба поиском стоит после модели, а не до неё: она нужна только вопросам, которые модель увела в GENERAL, и не должна
 * замедлять остальные. Какой шаг принял решение, пишется в метрику `bot.intent.decided`.
 *
 * @property rules шаг правил; `null` — выключен.
 * @property router семантический роутер; `null` — выключен.
 * @property llm классификатор-модель: решает всё, что не решили дешёвые шаги.
 * @property probe проба поиском после GENERAL; `null` — выключена.
 * @property meters реестр метрик.
 */
class CascadeIntentClassifier(
    private val rules: IntentStage?,
    private val router: IntentStage?,
    private val llm: IntentClassifier,
    private val probe: SearchProbe?,
    private val meters: MeterRegistry,
) : IntentClassifier {
    override suspend fun classify(query: String): Intent {
        rules?.decide(query)?.let { return decided("rules", it) }
        router?.decide(query)?.let { return decided("router", it) }
        val intent = llm.classify(query)
        if (intent == Intent.GENERAL && probe != null && probe.found(query)) return decided("probe", Intent.RAG)
        return decided("llm", intent)
    }

    /**
     * Отмечает, какой шаг выбрал ветку.
     *
     * @param stage имя шага для метрики.
     * @param intent выбранная ветка.
     */
    private fun decided(
        stage: String,
        intent: Intent,
    ): Intent {
        meters.counter("bot.intent.decided", "stage", stage, "intent", intent.name).increment()
        log.debug { "Ветку $intent выбрал шаг $stage" }
        return intent
    }
}
