package shuman.bsu.famcs.rag.assistant.configuration

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import shuman.bsu.famcs.rag.assistant.configuration.properties.BotMessagesProperties
import shuman.bsu.famcs.rag.assistant.configuration.properties.IntentProperties
import shuman.bsu.famcs.rag.assistant.configuration.properties.RagHandlerProperties
import shuman.bsu.famcs.rag.assistant.intent.classifier.GreetingMatcher
import shuman.bsu.famcs.rag.assistant.intent.classifier.IntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.AlwaysRagClassifier
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.CascadeIntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.LlmIntentClassifier
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.RetrievalSearchProbe
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.RuleIntentStage
import shuman.bsu.famcs.rag.assistant.intent.classifier.implementation.SemanticRouterStage
import shuman.bsu.famcs.rag.assistant.intent.generator.AnswerGenerator
import shuman.bsu.famcs.rag.assistant.intent.generator.implementation.LlmAnswerGenerator
import shuman.bsu.famcs.rag.assistant.intent.handler.IntentHandler
import shuman.bsu.famcs.rag.assistant.intent.handler.implementation.ChatHandler
import shuman.bsu.famcs.rag.assistant.intent.handler.implementation.RagHandler
import shuman.bsu.famcs.rag.assistant.intent.handler.implementation.ScheduleLinkHandler
import shuman.bsu.famcs.rag.assistant.intent.model.Intent
import shuman.bsu.famcs.rag.assistant.intent.model.IntentExamples
import shuman.bsu.famcs.rag.assistant.intent.model.IntentRules
import shuman.bsu.famcs.rag.knowledge.embedding.EmbeddingProvider
import shuman.bsu.famcs.rag.knowledge.retrieval.KnowledgeRetriever
import shuman.bsu.famcs.rag.llm.service.LlmClient
import shuman.bsu.famcs.rag.platform.text.PromptLibrary
import java.time.Clock

/**
 * Сборка веток ответа и классификатора.
 * Новая ветка добавляется новым бином [IntentHandler] и значением в [Intent]; остальной код не меняется.
 */
@Configuration(proxyBeanMethods = false)
class IntentConfiguration {
    /** Генерация ответа по найденным разделам: модель с ролью GENERATOR. */
    @Bean
    fun answerGenerator(
        llm: LlmClient,
        prompts: PromptLibrary,
        properties: RagHandlerProperties,
        clock: Clock,
    ): AnswerGenerator = LlmAnswerGenerator(
        llm = llm,
        prompts = prompts,
        noInfoMarker = properties.noInfoMarker,
        passageHeader = properties.passageHeader,
        extraNoInfoMarkers = properties.extraNoInfoMarkers,
        timeHints = clock.takeIf { properties.timeHints },
    )

    /** Ветка RAG: поиск в базе знаний и ответ по найденным разделам. */
    @Bean
    fun ragHandler(
        retriever: KnowledgeRetriever,
        generator: AnswerGenerator,
        properties: RagHandlerProperties,
        messages: BotMessagesProperties,
        clock: Clock,
    ): IntentHandler = RagHandler(
        retriever = retriever,
        generator = generator,
        properties = properties,
        noInfoText = messages.noInfo,
        llmUnavailableText = messages.llmUnavailableWithSources,
        zone = clock.zone,
    )

    /** Ветка SMALLTALK: приветствия и вопросы к самому боту, отвечает модель без базы знаний. */
    @Bean
    fun smalltalkHandler(
        llm: LlmClient,
        prompts: PromptLibrary,
    ): IntentHandler = ChatHandler(Intent.SMALLTALK, "smalltalk-system", llm, prompts)

    /** Ветка GENERAL: общие вопросы без фактов о факультете, отвечает модель без базы знаний. */
    @Bean
    fun generalHandler(
        llm: LlmClient,
        prompts: PromptLibrary,
    ): IntentHandler = ChatHandler(Intent.GENERAL, "general-system", llm, prompts)

    /** Ветка SCHEDULE: готового расписания нет, пользователю даётся ссылка на страницу расписания. */
    @Bean
    fun scheduleHandler(messages: BotMessagesProperties): IntentHandler = ScheduleLinkHandler(messages.schedule)

    /**
     * Классификатор веток по режиму из настроек: всегда RAG (`OFF`), модель с ролью CLASSIFIER (`LLM`)
     * или каскад правила → роутер → модель → проба поиском (`CASCADE`, шаги включаются по отдельности).
     */
    @Bean
    fun intentClassifier(
        llm: LlmClient,
        prompts: PromptLibrary,
        properties: IntentProperties,
        embeddings: EmbeddingProvider,
        retriever: KnowledgeRetriever,
        meters: MeterRegistry,
    ): IntentClassifier = when (properties.mode) {
        IntentProperties.Mode.OFF -> AlwaysRagClassifier

        IntentProperties.Mode.LLM -> LlmIntentClassifier(llm, prompts, GreetingMatcher())

        IntentProperties.Mode.CASCADE -> properties.cascade.let { cascade ->
            CascadeIntentClassifier(
                rules = if (cascade.rulesEnabled) {
                    RuleIntentStage(
                        IntentRules.fromYaml(resource(cascade.rulesLocation)),
                        GreetingMatcher(),
                    )
                } else {
                    null
                },
                router = cascade.router.takeIf { it.enabled }?.let {
                    SemanticRouterStage(embeddings, IntentExamples.fromYaml(resource(it.location)), it.minSimilarity, it.minMargin)
                },
                llm = LlmIntentClassifier(llm, prompts, GreetingMatcher()),
                probe = cascade.probe.takeIf { it.enabled }?.let { RetrievalSearchProbe(retriever, it.minRelevance) },
                meters = meters,
            )
        }
    }

    /**
     * Читает файл из ресурсов приложения.
     *
     * @param location путь внутри ресурсов.
     */
    private fun resource(location: String): String =
        requireNotNull(IntentConfiguration::class.java.getResourceAsStream("/$location")) { "Нет файла $location в ресурсах" }
            .use { it.readBytes().toString(Charsets.UTF_8) }
}
