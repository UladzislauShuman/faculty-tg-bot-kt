# Python Code Audit Report

Дата: 2026-05-10  
Scope: `src/**/*.py`  
Фокус: architecture, production readiness, maintainability, reliability, performance, security, typing, testing, observability.

Отчёт фиксирует проблемы и риски. Он не содержит плана рефакторинга и не предлагает implementation solutions.

## Executive Summary

Кодовая база уже движется в правильном направлении: есть Dependency Injector, выделенные retriever/indexing/evaluation/bot подсистемы, config-driven фичи и попытка разделить retrieval, reranking, generation и routing. При этом текущая реализация пока ближе к экспериментальному RAG-прототипу, чем к production-grade системе долгого сопровождения.

Главные системные риски:

- Ядро RAG зависит от `tg_bot`/PostgreSQL-истории, что нарушает layering и усложняет альтернативные entrypoints.
- Конфигурация разделена между YAML, env и hardcoded значениями.
- Есть блокирующие sync fallback-пути внутри async Telegram handler.
- Ингест и retrieval местами продолжают работу после серьёзных ошибок, создавая silent degradation.
- Безопасность загрузки данных ослаблена `verify=False` и использованием `pickle.load` для конфигурируемых артефактов.
- Evaluation мутирует DI container и использует production-like persistence, что снижает воспроизводимость метрик.

## Architecture

### A-01. RAG pipeline directly depends on Telegram/DB history

- Category: Architecture / Layering
- Severity: high
- Location: `src/pipelines/rag/pipeline.py:28`, `src/pipelines/rag/pipeline.py:259-277`
- Problem: `create_rag_chain` импортирует и создаёт `ReadOnlyPostgresHistory` из `src.tg_bot.db.history` прямо внутри RAG pipeline.
- Why this is a problem: Retrieval/generation слой становится зависимым от Telegram bot persistence слоя. Это обратное направление зависимости: domain-specific transport/storage протекает в reusable RAG core.
- Future impact: CLI, API, batch evaluation или другой транспорт будут вынуждены тянуть `tg_bot`, PostgreSQL history contract и связанные env-настройки. Любая смена session backend затронет RAG pipeline.

### A-02. Monolithic composition root

- Category: Architecture / Dependency Injection
- Severity: high
- Location: `src/di_containers.py:55-180`
- Problem: Один `Container` собирает процессоры, репозитории бота, retrievers, RAG chains, summarizer, semantic routing и evaluators.
- Why this is a problem: Жизненные циклы и границы ответственности смешаны. Невозможно легко поднять только evaluation graph, только bot graph или только indexing graph без знания всего контейнера.
- Future impact: По мере роста фич контейнер станет central god object; onboarding и isolated testing будут дорожать, а точечные изменения начнут ломать несвязанные подсистемы.

### A-03. RAG factory accepts persistence dependencies as `Any`

- Category: Architecture / API Boundary
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py:194-200`
- Problem: `create_rag_chain` принимает `answer_repo`, `session_repo`, `summarizer` без явных портов/протоколов.
- Why this is a problem: Фабрика RAG не описывает минимальный контракт памяти. Ошибки DI проявятся только глубоко в runtime, часто внутри LangChain callback/history path.
- Future impact: Замена памяти, внедрение другого backend или тестовых doubles будет сопровождаться хрупкими runtime failures.

### A-04. Semantic routing coupled to RAG pipeline for LLM creation

- Category: Architecture / Coupling
- Severity: medium
- Location: `src/pipelines/routing/router.py:192-200`
- Problem: `create_semantic_routing_service` импортирует `get_llm_from_config` из RAG pipeline.
- Why this is a problem: Routing модуль зависит от тяжёлого RAG module только ради фабрики LLM. Это увеличивает связность и подтягивает побочные эффекты импорта.
- Future impact: Изменения в `pipeline.py` могут неожиданно ломать routing, даже если routing концептуально независим от retrieval/generation chain.

### A-05. Evaluation mutates the DI container during run

- Category: Architecture / Dependency Injection
- Severity: high
- Location: `src/evaluation/runner.py` (`TestPipelineRunner.run`, container provider override)
- Problem: Evaluation runtime переопределяет provider контейнера (`data_processor.override`) во время прогона.
- Why this is a problem: Глобально видимое состояние контейнера меняется во время выполнения сценария. Это создаёт недетерминизм при параллельных или повторных прогонах.
- Future impact: Matrix evaluation и CI могут зависеть от порядка сценариев; state leakage между runs приведёт к неверным метрикам.

### A-06. Indexing processor contract is implicit

- Category: Architecture / Abstractions
- Severity: medium
- Location: `src/pipelines/indexing/pipeline.py:157-163`
- Problem: Parent document support определяется через `hasattr(processor, "process_with_parents")`.
- Why this is a problem: Расширение API процессора не выражено интерфейсом. Статический анализ и документация не показывают полный контракт.
- Future impact: Новые процессоры могут выглядеть совместимыми, но silently не поддерживать parent retrieval.

## Code Quality

### CQ-01. Inconsistent formatting and style

- Category: Code Quality / Consistency
- Severity: medium
- Location: `src/di_containers.py`, `src/tg_bot/repositories/implementations.py`, `src/evaluation/runner.py`, multiple modules
- Problem: В проекте смешаны отступы 2 и 4 пробела, разные стили line wrapping, разные языки комментариев и разные подходы к naming.
- Why this is a problem: Низкая style consistency повышает cognitive load и усложняет review. Разные стили часто маскируют реальные архитектурные различия.
- Future impact: Новым разработчикам сложнее понять локальные conventions; автоматическое форматирование позже создаст большой noisy diff.

### CQ-02. Extensive `print(...)` in library code

- Category: Code Quality / Observability
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py`, `src/pipelines/indexing/pipeline.py`, `src/retrievers/chroma_bm25.py`, `src/retrievers/qdrant_retriever.py`, `src/retrievers/rerankers.py`, `src/parsing_and_chunking/*.py`
- Problem: Статусы, ошибки и диагностические сообщения печатаются напрямую в stdout.
- Why this is a problem: Библиотечный код смешивает CLI UX и operational logging. Нет уровней, контекста, correlation id и стандартной фильтрации.
- Future impact: В проде логи станут шумными и плохо пригодными для расследования инцидентов.

### CQ-03. Duplicate RAG prompts

- Category: Code Quality / Duplication
- Severity: low
- Location: `src/pipelines/rag/pipeline.py:45-60`, `src/pipelines/rag/pipeline.py:62-75`
- Problem: В модуле есть два близких, но не идентичных prompt templates для QA.
- Why this is a problem: Поведение bot path и generation-only/evaluation path может постепенно расходиться.
- Future impact: Метрики offline evaluation могут перестать отражать production-поведение.

### CQ-04. Dead or misleading code artifacts

- Category: Code Quality / Hygiene
- Severity: low
- Location: `src/pipelines/indexing/pipeline.py:10`, `src/tg_bot/server-startup.py:13`, `src/tg_bot/db/base.py`
- Problem: Есть неиспользуемые импорты и устаревшие комментарии с неверными путями.
- Why this is a problem: Мелкий шум ухудшает навигацию и мешает строгим линтерам.
- Future impact: Технический долг будет накапливаться, а будущие cleanup PR станут больше и рискованнее.

## Maintainability

### M-01. Embedding initialization and E5 prefix logic are duplicated

- Category: Maintainability / Drift Risk
- Severity: medium
- Location: `src/pipelines/indexing/pipeline.py:20-45`, `src/retrievers/chroma_bm25.py:22-34`, `src/retrievers/qdrant_retriever.py:21-30`
- Problem: Настройка `HuggingFaceEmbeddings`, `normalize_embeddings`, device и E5 prefix handling повторяются в indexing и runtime retrieval.
- Why this is a problem: Train/serve mismatch в embeddings — один из самых опасных silent quality bugs для RAG.
- Future impact: Смена модели или параметров может быть внесена только в один путь, после чего качество retrieval деградирует без явной ошибки.

### M-02. Configuration source is split between YAML and environment

- Category: Maintainability / Configuration
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py:81-102`, `src/pipelines/rag/pipeline.py:187-204`
- Problem: LLM provider выбирается через `LLM_PROVIDER`, а параметры провайдера берутся из YAML. `OLLAMA_HOST` и `YANDEX_GPT_SECRET` также читаются напрямую.
- Why this is a problem: Один experiment configuration не полностью описывает фактическое runtime-поведение.
- Future impact: A/B runs, CI и локальные проверки будут невоспроизводимыми между машинами.

### M-03. Database access has competing abstractions

- Category: Maintainability / Persistence
- Severity: medium
- Location: `src/tg_bot/repositories/implementations.py:4-84`, `src/tg_bot/db/base.py`, `src/tg_bot/db/session_manager.py`
- Problem: Репозитории используют `asession` напрямую, при этом в проекте есть отдельные helpers/base abstractions для сессий.
- Why this is a problem: Нет единого паттерна транзакций, error handling и session lifecycle.
- Future impact: Новые репозитории будут копировать один из нескольких стилей, увеличивая расхождение поведения.

### M-04. Mixed package layout

- Category: Maintainability / Module Layout
- Severity: low
- Location: `src/retrievers`, `src/pipelines/rag`, `src/evaluation`, `src/tg_bot/*`
- Problem: Часть директорий оформлена как classic packages с `__init__.py`, часть работает как implicit namespace packages. Также есть `src/tg_bot/server-startup.py` с дефисом.
- Why this is a problem: Layout непоследователен для IDE, import tools и packaging.
- Future impact: При упаковке проекта как библиотеки или выделении подпакетов могут появиться import surprises.

## Scalability

### S-01. Sync fallback can block the bot event loop

- Category: Scalability / Async
- Severity: high
- Location: `src/tg_bot/handlers/common.py:82-94`
- Problem: При `AttributeError` handler вызывает `rag_chain.invoke(...)` внутри `async def`.
- Why this is a problem: Sync RAG/LLM call может заблокировать event loop на время retrieval/generation.
- Future impact: Один проблемный запрос способен ухудшить latency всех пользователей webhook-приложения.

### S-02. Misleading assumption about aiogram threading

- Category: Scalability / Runtime Assumptions
- Severity: medium
- Location: `src/tg_bot/handlers/common.py:70-72`
- Problem: Комментарий утверждает, что aiogram запускает handlers в потоках, поэтому blocking invoke допустим.
- Why this is a problem: Это опасная runtime assumption для async web server.
- Future impact: Будущие изменения могут опираться на неверное предположение и добавлять новые blocking calls.

### S-03. HyDE creates thread pools per hypothesis

- Category: Scalability / Resource Management
- Severity: medium
- Location: `src/retrievers/hyde_retriever.py:183-187`, `src/retrievers/hyde_retriever.py:203-237`
- Problem: Async path уводит работу в thread pool, а затем внутри каждого slot создаётся новый `ThreadPoolExecutor(max_workers=1)`.
- Why this is a problem: При конкурентных пользователях это создаёт лишние потоки и overhead на каждый query.
- Future impact: Tail latency и resource pressure будут расти нелинейно при включённом HyDE.

### S-04. Crawler queue uses `list.pop(0)`

- Category: Scalability / Algorithmic Complexity
- Severity: low
- Location: `src/pipelines/indexing/crawlers/website_crawler.py:52-78`
- Problem: BFS queue реализована списком с `pop(0)`, что даёт O(n) сдвиг на каждый элемент.
- Why this is a problem: На больших сайтах crawl становится квадратичным по числу URL.
- Future impact: Full indexing будет медленно деградировать при росте корпуса.

### S-05. Parent docstore is fully loaded into memory

- Category: Scalability / Memory
- Severity: medium
- Location: `src/retrievers/parent_document_retriever.py:19-32`
- Problem: Весь pickle docstore загружается в память при создании retriever.
- Why this is a problem: При росте сайта размер parent store может стать существенным для long-running bot process.
- Future impact: Memory footprint будет расти с корпусом, усложняя горизонтальное масштабирование.

## Reliability

### R-01. Ingestion swallows errors and returns empty results

- Category: Reliability / Error Handling
- Severity: high
- Location: `src/parsing_and_chunking/configurable_processor.py:49-51`, `src/parsing_and_chunking/markdown_processor.py:57-59`
- Problem: Любая ошибка скачивания или парсинга превращается в пустой список чанков.
- Why this is a problem: Индексация может завершиться «успешно» с неполным корпусом.
- Future impact: RAG качество упадёт из-за silent data loss, а root cause останется только в stdout.

### R-02. Parent docstore load failure silently degrades retrieval

- Category: Reliability / Error Handling
- Severity: medium
- Location: `src/retrievers/parent_document_retriever.py:19-32`
- Problem: Ошибка чтения pickle печатается, после чего создаётся retriever с пустым `docstore`.
- Why this is a problem: Система продолжает работу в деградированном режиме без structured error signal.
- Future impact: Parent document retrieval будет фактически отключён, но оператор может этого не заметить.

### R-03. Qdrant indexing always recreates collection

- Category: Reliability / Data Safety
- Severity: high
- Location: `src/pipelines/indexing/pipeline.py:115-125`
- Problem: `_index_qdrant` вызывает `QdrantVectorStore.from_documents(..., force_recreate=True)`.
- Why this is a problem: Любой запуск индексации удаляет и пересоздаёт коллекцию.
- Future impact: Ошибочный или частичный indexing run может уничтожить рабочую коллекцию.

### R-04. Active session creation is race-prone

- Category: Reliability / Concurrency
- Severity: high
- Location: `src/tg_bot/services/implementations.py:23-28`, `src/tg_bot/repositories/implementations.py:10-23`
- Problem: `get_or_create_active_session` делает read-then-create без видимого уникального ограничения на активную сессию.
- Why this is a problem: Параллельные запросы одного пользователя могут создать несколько active sessions.
- Future impact: `scalar_one_or_none` может упасть при нескольких active rows; история диалога станет несогласованной.

### R-05. Summary generation is race-prone

- Category: Reliability / Concurrency
- Severity: medium
- Location: `src/tg_bot/db/history.py:70-88`
- Problem: Несколько параллельных запросов при пустом summary могут одновременно вызвать summarizer и записать результат.
- Why this is a problem: Это лишняя LLM-нагрузка и last-write-wins поведение.
- Future impact: Под нагрузкой latency и стоимость будут расти, а summary может быть неочевидно перезаписан.

### R-06. Handlers lack top-level error handling

- Category: Reliability / User-Facing Failure
- Severity: medium
- Location: `src/tg_bot/handlers/common.py:12-103`
- Problem: В handlers нет явной обработки ошибок вокруг БД, semantic routing, RAG invocation и Telegram send.
- Why this is a problem: Любое исключение превращается в неуправляемый failure для пользователя.
- Future impact: Пользователь увидит молчание бота, а оператору будет трудно связать failure с конкретным request/session.

### R-07. Message handler accepts non-text updates

- Category: Reliability / Input Validation
- Severity: medium
- Location: `src/tg_bot/handlers/common.py:35-68`, `src/tg_bot/handlers/common.py:81-103`
- Problem: Broad `@common_router.message()` ловит любые сообщения; `message.text` может быть `None`.
- Why this is a problem: Routing и `save_answer` могут получить `None`, хотя модель `Answer.question` declared non-null text.
- Future impact: Ошибки БД или мусорные записи при стикерах, фото, voice messages и других non-text updates.

### R-08. Evaluation aggregates can hide partial failures

- Category: Reliability / Evaluation Integrity
- Severity: medium
- Location: `src/evaluation/runner.py`
- Problem: Ошибки отдельных questions/scenarios могут не попадать в aggregate results как explicit failed samples.
- Why this is a problem: Итоговые метрики могут считаться по surviving subset.
- Future impact: Reports будут завышать качество при нестабильном RAG/LLM path.

## Performance

### P-01. BM25 `k` is coupled to vector search `k`

- Category: Performance / Retrieval Tuning
- Severity: medium
- Location: `src/retrievers/chroma_bm25.py:70`
- Problem: `bm25_retriever.k` берётся из `retrievers.vector_store.search_k`.
- Why this is a problem: Dense и sparse retrievers имеют разные tuning properties.
- Future impact: Retrieval experiments будут менее точными; увеличение dense `k` может ненужно утяжелить BM25 branch.

### P-02. Async embedding parity is incomplete

- Category: Performance / Async
- Severity: medium
- Location: `src/retrievers/e5_query_embeddings.py:4-19`
- Problem: `E5QueryEmbeddings` реализует sync `embed_query`/`embed_documents`, но не явные async variants.
- Why this is a problem: Async retrieval может пройти через sync embedding work, потенциально блокируя event loop или внутренний executor фреймворка.
- Future impact: Tail latency бота будет ухудшаться при одновременных запросах.

### P-03. AsyncEnsemble parallelization differs between sync and async paths

- Category: Performance / Async Consistency
- Severity: medium
- Location: `src/retrievers/async_ensemble_retriever.py:13-41`
- Problem: Класс явно переопределяет только sync `rank_fusion` через `ThreadPoolExecutor`.
- Why this is a problem: Sync tests и async production path могут иметь разные latency characteristics.
- Future impact: Профилирование в CLI может не соответствовать поведению webhook bot.

### P-04. Evaluation judge calls are expensive and tightly coupled to main run

- Category: Performance / Evaluation
- Severity: medium
- Location: `src/evaluation/runner.py:144-163`
- Problem: Faithfulness и relevance judge calls выполняются как часть E2E loop и добавляют LLM latency к каждому sample.
- Why this is a problem: Full evaluation становится долгим и ресурсно дорогим; failures judge path влияют на perceived result.
- Future impact: Регулярные gates будут медленнее, а разработчики начнут избегать full runs.

## Security

### SEC-01. TLS certificate verification is disabled for ingestion

- Category: Security / Data Integrity
- Severity: critical
- Location: `src/pipelines/indexing/crawlers/website_crawler.py:66-68`, `src/parsing_and_chunking/configurable_processor.py:28-29`, `src/parsing_and_chunking/markdown_processor.py:20-21`
- Problem: HTTP requests используют `verify=False`.
- Why this is a problem: MITM может подменить контент, который затем попадёт в индекс и ответы бота.
- Future impact: Компрометация knowledge base, репутационные риски и потенциальная выдача пользователям вредного/ложного контента.

### SEC-02. Pickle artifacts are loaded from configurable paths

- Category: Security / Unsafe Deserialization
- Severity: high
- Location: `src/retrievers/chroma_bm25.py:58-64`, `src/retrievers/parent_document_retriever.py:23-27`, `src/pipelines/indexing/pipeline.py:185-186`
- Problem: Используется `pickle.load` для индексов/docstore без контроля происхождения и целостности.
- Why this is a problem: Unpickle недоверенного файла может выполнить произвольный код.
- Future impact: Компрометация runtime при подмене артефактов на диске, в CI cache или shared volume.

### SEC-03. Full user queries are logged

- Category: Security / Privacy
- Severity: medium
- Location: `src/util/callbacks.py:19-22`
- Problem: `ProfilingCallbackHandler` пишет полный retrieval query в logs.
- Why this is a problem: Пользовательский ввод может содержать персональные данные или чувствительный контент.
- Future impact: Утечки через centralized logging, backup logs или сторонние observability systems.

### SEC-04. Telegram webhook lacks visible request secret handling

- Category: Security / Webhook
- Severity: medium
- Location: `src/tg_bot/server-startup.py:18-24`, `src/tg_bot/server-startup.py:62-70`
- Problem: В коде не видно использования Telegram `secret_token` или проверки дополнительного shared secret для webhook endpoint.
- Why this is a problem: Публичный webhook endpoint сложнее защитить от spoofed traffic.
- Future impact: Повышенный риск abuse endpoint и лишней нагрузки на bot/RAG stack.

### SEC-05. Telegram token is read directly and may be `None`

- Category: Security / Configuration
- Severity: medium
- Location: `src/tg_bot/server-startup.py:43-45`
- Problem: `Bot(token=os.getenv("TGSERVER__TOKEN"))` создаётся без явной проверки токена на месте.
- Why this is a problem: Конфигурационная ошибка проявится поздно и неструктурированно.
- Future impact: Диагностика deployment failure будет менее очевидной.

### SEC-06. User content and PII are stored in plaintext

- Category: Security / Data Protection
- Severity: low
- Location: `src/tg_bot/models/user.py`, `src/tg_bot/models/answer.py`, `src/tg_bot/models/session.py`
- Problem: Telegram user profile fields, questions, answers and summaries хранятся как plaintext.
- Why this is a problem: Это ожидаемо для MVP, но важно как data protection risk.
- Future impact: При production rollout появятся требования к доступам, retention, backups и audit logging.

## Typing

### T-01. Public factories use broad `dict` and `Any`

- Category: Typing / API Contracts
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py`, `src/pipelines/indexing/pipeline.py`, `src/retrievers/chroma_bm25.py`, `src/retrievers/qdrant_retriever.py`
- Problem: Основные фабрики принимают raw `dict` и `Any` вместо typed config/contracts.
- Why this is a problem: Ошибки ключей и несовместимость зависимостей не ловятся статически.
- Future impact: Любая реорганизация config.yaml будет рискованной и runtime-only.

### T-02. Protocols mixed with `@abstractmethod`

- Category: Typing / Protocol Design
- Severity: low
- Location: `src/tg_bot/services/interfaces.py`, `src/tg_bot/repositories/interfaces.py`
- Problem: `Protocol` используется вместе с `@abstractmethod`.
- Why this is a problem: Это смешивает structural typing и ABC mental model.
- Future impact: Разработчики могут неверно ожидать runtime enforcement от Protocol.

### T-03. Async retriever callback type is misleading

- Category: Typing / Framework Contract
- Severity: low
- Location: `src/retrievers/parent_document_retriever.py:62-66`
- Problem: `_aget_relevant_documents` аннотирует `run_manager` синхронным `CallbackManagerForRetrieverRun`.
- Why this is a problem: Типы не отражают async contract LangChain.
- Future impact: Апгрейды LangChain или strict type checking могут выявить несовместимость поздно.

### T-04. Services and repositories return ORM objects after session close

- Category: Typing / Persistence Semantics
- Severity: medium
- Location: `src/tg_bot/repositories/implementations.py:19-23`, `src/tg_bot/repositories/implementations.py:49-60`, `src/tg_bot/repositories/implementations.py:68-75`
- Problem: Репозитории возвращают ORM instances из context manager с закрытой session.
- Why this is a problem: Даже при `expire_on_commit=False` это неочевидный contract для callers.
- Future impact: Добавление lazy relationships или изменение session options приведёт к detached instance surprises.

## Testing

### TEST-01. Evaluation uses production DI and persistence concepts

- Category: Testing / Isolation
- Severity: high
- Location: `src/evaluation/runner.py`, `src/evaluation/matrix_runner.py`
- Problem: E2E evaluation использует тот же container, bot services, session services и answer persistence concepts, включая fixed test user/session behavior.
- Why this is a problem: Метрики зависят от состояния БД и side effects.
- Future impact: Невоспроизводимые отчёты, загрязнение БД и сложность запуска параллельных test jobs.

### TEST-02. Matrix index isolation is incomplete for Qdrant

- Category: Testing / Reproducibility
- Severity: medium
- Location: `src/evaluation/matrix_runner.py`, `src/pipelines/indexing/pipeline.py:98-125`
- Problem: Test path isolation явно работает с Chroma/BM25 путями, но Qdrant использует одну collection name and `force_recreate=True`.
- Why this is a problem: Сценарии matrix могут перезаписывать одну и ту же Qdrant коллекцию.
- Future impact: Сравнение retriever/chunker scenarios будет невоспроизводимым.

### TEST-03. Metrics are heuristic and can mislead decisions

- Category: Testing / Metric Validity
- Severity: medium
- Location: `src/evaluation/runner.py:135-203`, `src/evaluation/metrics.py`
- Problem: Hit rate основан на простом substring/stem heuristic; judge failures могут превращаться в низкие scores.
- Why this is a problem: Метрики могут измерять не то, что ожидает команда.
- Future impact: Архитектурные решения будут приниматься по noisy/biased сигналам.

### TEST-04. Monolithic evaluation runner is hard to unit test

- Category: Testing / Testability
- Severity: medium
- Location: `src/evaluation/runner.py`
- Problem: `TestPipelineRunner` соединяет signals, filesystem, DB services, RAG chains, reports, traces and metric aggregation.
- Why this is a problem: Невозможно дешево тестировать отдельные элементы без full integration setup.
- Future impact: Regression coverage будет отставать от изменений в RAG pipeline.

## Observability

### O-01. Lack of structured request-level logging in bot handlers

- Category: Observability / Incident Debugging
- Severity: medium
- Location: `src/tg_bot/handlers/common.py:35-103`
- Problem: Handler path не логирует структурированно `user_id`, `session_id`, route decision, RAG success/failure, latency and error context.
- Why this is a problem: Инциденты трудно связывать с конкретным пользователем/сессией и stage.
- Future impact: Production debugging будет опираться на разрозненные stdout/log fragments.

### O-02. Timing logs are partial and mixed with callbacks

- Category: Observability / Consistency
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py:133-174`, `src/pipelines/rag/pipeline.py:221-250`, `src/util/callbacks.py`
- Problem: Timing реализован одновременно custom wrappers, callback handler и direct logger calls.
- Why this is a problem: Нет единой модели trace/span. Одни этапы логируются на уровне pipeline, другие callback-based.
- Future impact: Latency regression analysis будет сложным и неполным.

### O-03. Silent fallback paths are not externally visible

- Category: Observability / Degradation
- Severity: medium
- Location: `src/retrievers/parent_document_retriever.py`, `src/parsing_and_chunking/*.py`, `src/tg_bot/services/summarizer.py`
- Problem: Несколько важных деградаций завершаются empty output, fallback child docs или empty summary.
- Why this is a problem: Система продолжает отвечать, но качество падает без явного operational signal.
- Future impact: Пользовательские жалобы станут первым индикатором проблем качества.

## Technical Debt

### TD-01. Hardcoded sparse model duplicated across indexing and retrieval

- Category: Technical Debt / Configuration
- Severity: medium
- Location: `src/pipelines/indexing/pipeline.py:109`, `src/retrievers/qdrant_retriever.py:43-44`
- Problem: `FastEmbedSparse(model_name="Qdrant/bm25")` зашит в двух местах.
- Why this is a problem: Нарушается config-driven experiment principle.
- Future impact: Смена sparse strategy может привести к mismatch между индексом и runtime retrieval.

### TD-02. Reranker defaults to enabled when config key is missing

- Category: Technical Debt / Configuration Safety
- Severity: medium
- Location: `src/retrievers/rerankers.py:12-15`
- Problem: `reranker_conf.get('enabled', True)` включает heavy reranker при неполном конфиге.
- Why this is a problem: Отсутствие ключа трактуется как explicit enable.
- Future impact: Неполные configs в CI/dev/prod могут внезапно получить большую latency и memory footprint.

### TD-03. Global import-time side effects

- Category: Technical Debt / Global State
- Severity: medium
- Location: `src/pipelines/rag/pipeline.py:30`, `src/tg_bot/db/settings.py:28-39`, `src/tg_bot/db/orm.py:13-23`, `src/tg_bot/db/session_manager.py:17-19`
- Problem: Импорты загружают `.env`, создают settings/engine/sessionmaker и monkeypatch стандартной библиотеки.
- Why this is a problem: Порядок импортов меняет состояние процесса.
- Future impact: Тесты, workers и CLI будут хрупкими при изменении entrypoint или окружения.

### TD-04. Legacy and experimental features remain interwoven

- Category: Technical Debt / Evolution
- Severity: medium
- Location: `src/retrievers/hyde_retriever.py`, `src/retrievers/hyde_trace_context.py`, `src/pipelines/rag/pipeline.py`, `src/evaluation/runner.py`
- Problem: HyDE, tracing, routing, memory and timing concerns встроены в основные paths.
- Why this is a problem: Экспериментальные фичи увеличивают сложность core paths даже когда отключены.
- Future impact: Новые эксперименты будут наслаиваться на уже сложный runtime graph.

## Quick Wins

Этот раздел фиксирует низкоуровневые проблемные зоны, которые выглядят относительно небольшими по blast radius. Это не implementation plan.

### QW-01. Remove misleading comments and stale imports

- Category: Quick Wins / Hygiene
- Severity: low
- Location: `src/tg_bot/handlers/common.py:70-72`, `src/tg_bot/db/base.py`, `src/tg_bot/server-startup.py:13`, `src/pipelines/indexing/pipeline.py:10`
- Problem: Комментарии и импорты вводят в заблуждение или не используются.
- Why this is a problem: Они ухудшают доверие к коду.
- Future impact: Новые разработчики будут делать неверные runtime assumptions.

### QW-02. Standardize logging boundary

- Category: Quick Wins / Observability
- Severity: medium
- Location: multiple files with `print(...)`
- Problem: Логирование и CLI output смешаны.
- Why this is a problem: Ухудшается production diagnosability.
- Future impact: Накопление logging debt перед production rollout.

### QW-03. Clarify config keys whose behavior is currently implicit

- Category: Quick Wins / Configuration
- Severity: medium
- Location: `src/retrievers/rerankers.py`, `src/retrievers/chroma_bm25.py`, `src/pipelines/indexing/pipeline.py`
- Problem: Некоторые важные параметры имеют hidden defaults or hardcoded values.
- Why this is a problem: Конфиг выглядит как source of truth, но не полностью управляет runtime.
- Future impact: Эксперименты будут частично невоспроизводимыми.

## Critical Risks

### CR-01. Knowledge base poisoning through disabled TLS verification

- Category: Critical Risk / Security
- Severity: critical
- Location: ingestion requests in crawler/processors
- Problem: Контент базы знаний загружается без проверки TLS.
- Why this is a problem: Данные, которым доверяет RAG, могут быть подменены до индексации.
- Future impact: Бот будет уверенно отвечать подменённой информацией, а источником проблемы будет не LLM, а compromised ingestion.

### CR-02. Event loop blocking in Telegram handler

- Category: Critical Risk / Availability
- Severity: high
- Location: `src/tg_bot/handlers/common.py:82-94`
- Problem: Sync fallback inside async handler может заблокировать весь webhook process.
- Why this is a problem: Availability бота зависит от корректности async contract LangChain chain.
- Future impact: Под нагрузкой один slow query может деградировать сервис для всех пользователей.

### CR-03. Unsafe deserialization in runtime startup path

- Category: Critical Risk / Security
- Severity: high
- Location: `src/retrievers/chroma_bm25.py`, `src/retrievers/parent_document_retriever.py`
- Problem: Runtime retrieval path загружает pickle artifacts.
- Why this is a problem: Подмена файла превращается в code execution vector.
- Future impact: Shared volumes, CI artifacts or compromised host can become execution boundary bypass.

### CR-04. Evaluation metrics can be non-reproducible

- Category: Critical Risk / Decision Quality
- Severity: high
- Location: `src/evaluation/runner.py`, `src/evaluation/matrix_runner.py`, `src/di_containers.py`
- Problem: Evaluation мутирует DI, использует live persistence concepts and may share Qdrant collection across scenarios.
- Why this is a problem: Roadmap decisions depend on metrics; non-reproducible metrics lead to wrong technical choices.
- Future impact: Команда может включать/отключать фичи на основании недостоверных reports.

### CR-05. RAG core is not transport-agnostic

- Category: Critical Risk / Long-term Architecture
- Severity: high
- Location: `src/pipelines/rag/pipeline.py`, `src/di_containers.py`
- Problem: RAG chain creation hard-codes bot persistence concerns.
- Why this is a problem: Core RAG нельзя независимо использовать как library/service without bot stack.
- Future impact: Переход к API service, worker architecture или нескольким клиентам потребует глубокого архитектурного изменения.

## Production Readiness Assessment

- Production readiness: medium-low. Основные RAG фичи есть, но security, observability, async safety and config reproducibility недостаточны для спокойной эксплуатации.
- Enterprise readiness: low-medium. Нет явной модели секретов/PII/retention, есть unsafe deserialization and disabled TLS verification.
- Long-term maintainability: medium. Модульность намечена, но boundaries размыты и DI container перегружен.
- Onboarding: medium. ROADMAP и config помогают, но style inconsistency and hidden contracts усложняют вход.
- Feature extensibility: medium. Config-driven подход полезен, но часть параметров hardcoded and core graph tightly coupled.

## Most Important Systemic Issues

1. Layering inversion: RAG core depends on bot DB/history.
2. Configuration drift: YAML, env and hardcoded values coexist.
3. Async uncertainty: production path can differ from CLI/test path and can block event loop.
4. Silent degradation: ingestion, docstore, summary and evaluation failures can be hidden.
5. Data safety risks: `verify=False`, `pickle.load`, `force_recreate=True`.
6. Evaluation reproducibility risk: mutable DI and shared persistence/index state.

