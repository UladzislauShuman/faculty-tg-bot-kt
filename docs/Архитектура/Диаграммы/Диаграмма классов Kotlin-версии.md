# Диаграмма классов — Kotlin-порт (реализация на 2026-10-14)

**Живой документ.** Снимок Python — [`docs/Архитектура/Диаграммы/Диаграмма классов Python-версии.md`](<Диаграмма классов Python-версии.md>), не редактируется. Эта версия приведена в соответствие с кодом в `faculty-tg-bot-kt/rag`: пакеты, интерфейсы заменяемых частей и связи. Прежний черновик (до реализации) заменён.

Принципы: пакеты по модулям и функциям (внутри функции слои `service`, `repository`, `model`, `exception`); зависимости через конструктор; интерфейс там, где есть реальная замена (другой провайдер, хранилище, режим); Spring только в `*Configuration`; ядро не знает о Telegram.

## 0. Раскладка пакетов (с 2026-10-14)

Корень `shuman.bsu.famcs.rag`. Один класс на файл. Подробности и порядок чтения кода — `faculty-tg-bot-kt/rag/README.md`.

```
api/                  RagService, UserService, FeedbackService, ConversationService, AdminService; model/ (запрос, ответ, статусы)
ui/telegram/          configuration(+properties), handler, gateway(+implementation), poller, dispatcher, model, exception, notification, security, logging, util
ui/http/              configuration(+properties), controller, dto
assistant/            configuration(+properties)
  pipeline/           service (AnswerPipeline, Prechecks, AnswerRecorder, ReplyAssembler), service/implementation (RagServiceImpl), model
  intent/             classifier(+implementation), handler(+implementation), model
  dialog/             service, rewriter(+implementation), repository(+jdbc), model
  user/               service/implementation, repository(+jdbc)
  limit/              service(+implementation), repository(+jdbc), model, exception
  feedback/           service/implementation, repository(+jdbc), model
knowledge/            configuration(+properties), model, chunking, embedding, rerank, sparse, store, source, onnx, retrieval, indexing(+job, repository), health
llm/                  configuration(+properties), model, exception, provider(+implementation), service(+implementation)
admin/                configuration(+properties), service/implementation, repository(+jdbc), maintenance(+repository), model
platform/             configuration(+properties), identifier, database, runtime, text, privacy, notification, metrics
```

Правила, которые проверяет `ArchitectureTest`: `ui` не знает `assistant`, `knowledge`, `llm`, `admin`; `api` не знает реализаций; `platform` не знает модулей; к `Database` обращаются только `repository/jdbc` и классы сборки; `@ConfigurationProperties` лежат в `configuration/properties`, `@Configuration` — в `configuration`.

## 1. Путь вопроса: ядро и ветки

```mermaid
classDiagram
    class RagService {
        <<interface>>
        +ask(RagRequest) RagReply
    }
    class RagServiceImpl
    class Prechecks {
        +check(RagRequest) Precheck
    }
    class RequestLimiterImpl {
        +withAdmission(userId, block) Admission
    }
    class WorkQueueImpl {
        +withSlot(block)
    }
    class AnswerPipeline {
        +run(userId, question) PipelineResult
    }
    class AnswerRecorder
    class ReplyAssembler {
        +assemble(HandlerOutput) String
    }
    RagService <|.. RagServiceImpl
    RagServiceImpl --> Prechecks
    RagServiceImpl --> RequestLimiterImpl
    RagServiceImpl --> WorkQueueImpl
    RagServiceImpl --> AnswerPipeline
    RagServiceImpl --> AnswerRecorder
    RagServiceImpl --> ReplyAssembler

    class QueryRewriter {
        <<interface>>
        +rewrite(question, context) String
    }
    class IdentityQueryRewriter
    class LlmQueryRewriter
    QueryRewriter <|.. IdentityQueryRewriter
    QueryRewriter <|.. LlmQueryRewriter

    class IntentClassifier {
        <<interface>>
        +classify(query) Intent
    }
    class AlwaysRagClassifier
    class LlmIntentClassifier
    IntentClassifier <|.. AlwaysRagClassifier
    IntentClassifier <|.. LlmIntentClassifier
    LlmIntentClassifier --> GreetingMatcher

    class IntentHandler {
        <<interface>>
        +intent: Intent
        +handle(HandlerInput) HandlerOutput
    }
    class RagHandler
    class ChatHandler
    class ScheduleLinkHandler
    IntentHandler <|.. RagHandler
    IntentHandler <|.. ChatHandler
    IntentHandler <|.. ScheduleLinkHandler

    AnswerPipeline --> ContextManager
    AnswerPipeline --> QueryRewriter
    AnswerPipeline --> IntentClassifier
    AnswerPipeline --> IntentHandler
    RagHandler --> KnowledgeRetriever
    RagHandler --> LlmClient
    ChatHandler --> LlmClient
    LlmQueryRewriter --> LlmClient
    LlmIntentClassifier --> LlmClient
```

Ветки: `RAG` (`RagHandler`), `SCHEDULE` (`ScheduleLinkHandler`, ссылка), `SMALLTALK` и `GENERAL` (два экземпляра `ChatHandler` с разными промптами). Новая ветка — значение в `Intent` и новый `IntentHandler`; `AnswerPipeline` проверяет при старте, что обработчики есть для всех веток.

## 2. Диалог, лимиты, обратная связь

```mermaid
classDiagram
    class ContextManager {
        +open(userId) DialogContext
        +record(context, question, answer) Long
        +reset(userId)
    }
    class HistoryWindow {
        +select(messages) Selection
    }
    class ConversationSummarizer
    class ConversationRepository {
        <<interface>>
    }
    class UserService {
        <<interface>>
        +visit()
        +grantConsent()
        +forget()
    }
    ConversationRepository <|.. ConversationRepositoryJdbcImpl
    class UserRepository {
        <<interface>>
    }
    UserService <|.. UserServiceImpl
    UserServiceImpl --> UserRepository
    UserRepository <|.. UserRepositoryJdbcImpl
    ContextManager ..|> ConversationService
    ContextManager --> ConversationRepository
    ContextManager --> HistoryWindow
    ContextManager --> ConversationSummarizer

    class UsageRepository {
        <<interface>>
    }
    class ProcessedUpdateRepository {
        <<interface>>
    }
    UsageRepository <|.. UsageRepositoryJdbcImpl
    ProcessedUpdateRepository <|.. ProcessedUpdateRepositoryJdbcImpl
    class BudgetGuard {
        +mode() BudgetMode
        +onUsage()
    }
    class MinuteWindow
    class InFlightGuard
    RequestLimiterImpl --> InFlightGuard
    RequestLimiterImpl --> MinuteWindow
    RequestLimiterImpl --> BudgetGuard
    RequestLimiterImpl --> UsageRepository
    BudgetGuard --> UsageRepository
    BudgetGuard --> AdminNotifier
    BudgetGuard ..|> LlmUsageListener

    class AnswerLogRepository {
        <<interface>>
    }
    class FeedbackService {
        <<interface>>
    }
    class FeedbackRepository {
        <<interface>>
    }
    AnswerLogRepository <|.. AnswerLogRepositoryJdbcImpl
    FeedbackService <|.. FeedbackServiceImpl
    FeedbackServiceImpl --> FeedbackRepository
    FeedbackRepository <|.. FeedbackRepositoryJdbcImpl
    AnswerRecorder --> AnswerLogRepository
    AnswerRecorder --> UsageRepository
    AnswerRecorder --> ContextManager

    class AdminNotifier {
        <<interface>>
    }
    AdminNotifier <|.. TelegramAdminNotifier
    AdminNotifier <|.. LoggingAdminNotifier
```

## 3. Знания и модели

```mermaid
classDiagram
    class KnowledgeRetriever {
        +retrieve(query) RetrievalResult
    }
    class EmbeddingProvider {
        <<interface>>
        +embedQuery()
        +embedDocuments()
    }
    class Reranker {
        <<interface>>
        +score(query, passages)
    }
    class KnowledgeBaseReader {
        <<interface>>
    }
    class KnowledgeBaseWriter {
        <<interface>>
    }
    class KnowledgeCollections {
        <<interface>>
    }
    EmbeddingProvider <|.. OnnxEmbeddingProvider
    Reranker <|.. OnnxCrossEncoderReranker
    KnowledgeBaseReader <|.. QdrantKnowledgeReader
    KnowledgeBaseWriter <|.. QdrantKnowledgeWriter
    KnowledgeCollections <|.. QdrantCollections
    OnnxEmbeddingProvider --> OnnxSession
    OnnxCrossEncoderReranker --> OnnxSession
    KnowledgeRetriever --> EmbeddingProvider
    KnowledgeRetriever --> Bm25SparseEncoder
    KnowledgeRetriever --> KnowledgeBaseReader
    KnowledgeRetriever --> Reranker

    class DataSource {
        <<interface>>
        +snapshot()
        +fetch(url)
    }
    class Chunker {
        <<interface>>
        +chunk(document) ChunkedDocument
    }
    DataSource <|.. WebsiteDataSource
    Chunker <|.. ParentChildHtmlChunker
    WebsiteDataSource --> SiteCrawler
    SiteCrawler --> PageFetcher
    class Indexer {
        +run(mode) IndexReport
    }
    Indexer --> DataSource
    Indexer --> Chunker
    Indexer --> EmbeddingProvider
    Indexer --> KnowledgeBaseWriter
    Indexer --> KnowledgeCollections
    Indexer --> SourceDocumentRepository
    Indexer --> IndexRunRepository
    class IndexingJob
    IndexingJob --> Indexer
```

Новый источник данных (PDF, DOCX, расписание) — реализация `DataSource` плюс при необходимости `Chunker` для своего `mediaType`. Другой поиск (GraphRAG) — реализации `KnowledgeBaseReader`/`KnowledgeBaseWriter` и новый `IntentHandler` или замена `KnowledgeRetriever`.

## 4. Модели языка и Telegram

```mermaid
classDiagram
    class LlmClient {
        <<interface>>
        +complete(LlmRequest) LlmReply
    }
    class ResilientLlmClient
    class ManagedProvider {
        +call(call, timeout)
    }
    class LlmProvider {
        <<interface>>
        +chat(call) ProviderReply
    }
    LlmClient <|.. ResilientLlmClient
    ResilientLlmClient --> ManagedProvider
    ManagedProvider --> LlmProvider
    LlmProvider <|.. ChatModelProvider
    ChatModelProvider --> ChatModel : LangChain4j
    ManagedProvider --> ReplyValidator
    ResilientLlmClient --> LlmUsageListener

    class TelegramGateway {
        <<interface>>
    }
    TelegramGateway <|.. KtgbotapiGateway
    class TelegramBotHandler
    class TelegramPoller
    TelegramPoller --> TelegramBotHandler
    TelegramBotHandler --> RagService
    TelegramBotHandler --> TelegramGateway
    TelegramBotHandler --> UserService
    TelegramBotHandler --> FeedbackService
    TelegramBotHandler --> AdminService
    class AdminService {
        <<interface>>
    }
    AdminService <|.. AdminServiceImpl
    AdminServiceImpl --> StatisticsRepository
    AdminServiceImpl --> AdminAuditRepository
    StatisticsRepository <|.. StatisticsRepositoryJdbcImpl
    AdminAuditRepository <|.. AdminAuditRepositoryJdbcImpl
```

Роли LLM (`CLASSIFIER`, `REWRITER`, `GENERATOR`, `CHAT`, `SUMMARIZER`) настраиваются отдельно: провайдер, модель, температура, таймаут, цепочка резервов. Провайдеры: `OLLAMA`, `OPENAI_COMPATIBLE` (YandexGPT, DeepSeek, Qwen); GigaChat не написан.

## 5. Отличия от черновика

| Черновик | Реализация | Причина |
|---|---|---|
| `DataSourceProcessor` | `DataSource` (снимок источника + загрузка страницы) | Индексатору нужен список страниц и выборочная загрузка для проверки удалений |
| `IndexingOrchestrator`, `RagOrchestrator` | `Indexer`, `AnswerPipeline` | Имена по смыслу; оркестратор явный, не граф |
| `KnowledgeBaseReader.retrieve` | `KnowledgeBaseReader.search` (поиск), а порядок «векторы → слияние → родитель → реранкер» в `KnowledgeRetriever` | Хранилище не должно знать про реранкер |
| `RateLimiter` | `RequestLimiterImpl` + `MinuteWindow` + `InFlightGuard` + `BudgetGuard` | Четыре независимых правила, у каждого своя проверка |
| Статусов пять | Шесть: добавлен `REJECTED` | Нет согласия, не текст, длинно, обслуживание, дубль, устаревшее нельзя честно назвать ни ошибкой, ни перегрузкой |
| Очередь: канал + воркеры | `WorkQueueImpl`: семафор + счётчик ожидающих + срок ожидания | Та же семантика, меньше деталей |
| `PromptBuilder` | `PromptLibrary` (файлы в ресурсах) + `Templates` | Промпт — текст, который правится без пересборки |
| Не было | `TelegramGateway`, `AdminService`, `AdminNotifier`, `FeedbackService`, `RequestLimiter`, `WorkQueue`, `IndexRunner` как интерфейсы | Логика бота и ядро проверяются без сети и без настоящих реализаций |
| Не было | `UpdateDispatcher` (лимит и дренаж обработчиков Telegram), `Alerts` (оповещения с ограничением частоты), `TokenRedaction`, `KsLogBridge` | Результат ревью: остановка без потери принятых вопросов, защита токена в журнале |
