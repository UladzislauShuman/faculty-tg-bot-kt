# Архитектурные решения FPMI RAG Bot

Документ фиксирует ключевые технические решения текущей версии системы: как устроены данные, поиск, маршрутизация запросов, память диалога, цепочка RAG и работа с LLM. Отсылки к коду указаны как пути к файлам в репозитории.

---

## 1. Введение и принципы

**Назначение.** Telegram-бот отвечает на вопросы о ФПМИ БГУ, опираясь на официальный контент сайта и связанные документы. Ответ строится через Retrieval-Augmented Generation (RAG): сначала извлекаются релевантные фрагменты базы знаний, затем языковая модель формулирует ответ по инструкциям и переданному контексту.

**Единый конфиг.** Поведение системы задаётся в [config/config.yaml](config/config.yaml): активный тип ретривера, параметры Qdrant, parent-document, память, семантический роутинг, модели провайдеров, окно контекста LLM (`num_ctx`), эмбеддинги и прочее. CLI и переменные окружения могут переопределять часть полей на время запуска (см. [main.py](main.py)).

**Композиция зависимостей.** Сборка сервисов, ретриверов и цепочек LangChain централизована в [src/di_containers.py](src/di_containers.py): бизнес-код не создаёт LLM и ретриверы напрямую, а получает их через контейнер dependency-injector по загруженному конфигу.

**Конфигурируемые эксперименты.** Переключение режимов индексации, типа хранилища, включения реранкера и parent-retrieval выполняется без переписывания оркестратора — только изменением YAML и при необходимости переиндексации.

**Детали из кодовой базы и конфига.**

- Загрузка YAML — в начале `main()` из [`config/config.yaml`](config/config.yaml); сразу после парсинга вызывается [`_apply_rag_stack_env_overrides`](main.py): модели эмбеддингов, основная Ollama, реранкер, судья eval, роутинг, summary, HyDE, eval-эмбеддинги и **`RAG_OLLAMA_NUM_CTX`** → `providers.ollama.num_ctx` (только если значение — целое число в env).
- Часть поведения задаётся без YAML: **`LLM_PROVIDER`** выбирает блок основной генерации внутри [`get_llm_from_config`](src/pipelines/rag/pipeline.py); **`OLLAMA_HOST`** подставляет `base_url` для Ollama; **`RAG_TIMING_LOGS`** в [`main.py`](main.py) может отключить логирование `[TIMING]` несмотря на `rag_pipeline.stage_timing_logs.enabled`.
- Композиция в [`Container`](src/di_containers.py): `providers.Selector` по **`retrievers.active_type`** (`chroma_bm25` | `qdrant`) → базовый ретривер → опционально **`_wrap_with_parent_retriever`** → **`create_final_retriever`** (реранкер через **`ContextualCompressionRetriever`**) → **`create_rag_chain`** / **`create_chat_only_chain`** и **`create_semantic_routing_service`**.
- Индексатор и eval создаются тем же конфигом после CLI-переопределений (`python main.py index …`, `test`, `--hyde`, `--chunker`, `--memory-off` и т.д.) — см. парсер аргументов в [`main.py`](main.py).

---

## 2. Загрузка контента, Markdown и Parent–Child чанкинг

### 2.1 От HTML к тексту для индексации

Два основных пути обработки страниц:

1. **Markdown-пайплайн без родителей** — класс [MarkdownProcessor](src/parsing_and_chunking/markdown_processor.py): HTTP GET страницы, разбор через BeautifulSoup, выделение основного блока (`div#block-famcs-content` или `article`), удаление служебных тегов, конвертация тела в Markdown через `markdownify`, затем разбиение по заголовкам (`MarkdownHeaderTextSplitter`, уровни `#`, `##`, `###`). Метаданные дополняются `source` и `title`.

2. **Parent–Child пайплайн** — используется [ConfigurableProcessor](src/parsing_and_chunking/configurable_processor.py) с чанкером [ParentChildHTMLChunker](src/parsing_and_chunking/chunkers/parent_child_chunker.py): страница снова загружается по HTTP и передаётся как один `Document` с полным HTML; дальше HTML преобразуется в Markdown и режется по тем же заголовкам, формируя **родительские** документы.

Индексирующий оркестратор [run_indexing](src/pipelines/indexing/pipeline.py) для каждого URL вызывает либо `process_with_parents` (если у процессора есть этот метод), либо обычный `process`.

### 2.2 Что такое родитель и что такое ребёнок

- **Родитель (parent)** — логический фрагмент текста после нарезки по Markdown-заголовкам одной страницы. У каждого родителя в метаданных есть стабильный `doc_id` (UUID при отсутствии).

- **Ребёнок (child)** — подотрезок родительского текста через `RecursiveCharacterTextSplitter` (размер и перекрытие задаются в конфиге `parent_document.child_chunk_size` и overlap в коде чанкера). В метаданных ребёнка хранится **`parent_id`**, ссылающийся на `doc_id` родителя. Поле `doc_id` у ребёнка удаляется, чтобы не дублировать идентичность родителя и потомка.

Поиск по векторному хранилищу выполняется по **дочерним** чанкам (меньший масштаб — выше точность семантического попадания в нужный абзац).

### 2.3 Parent docstore и Qdrant: куда что попадает

После обхода всех URL пайплайн индексации ([pipeline.py](src/pipelines/indexing/pipeline.py)):

1. Если `parent_document.enabled: true` и список родителей непустой, строится словарь `{doc_id: Document}` и сохраняется в файл **`parent_document.docstore_path`** (по умолчанию `data/parent_docstore.pkl`). Это и есть **parent docstore**: быстрый локальный словарь полных текстов родителей для последующей подстановки в промпт.

2. Всем **дочерним** чанкам назначается **`chunk_id`** (MD5 от `source` + `page_content`) для трассировки и дедупликации при слиянии результатов поиска.

3. В зависимости от `retrievers.active_type` дочерние чанки индексируются в выбранное хранилище. Для актуальной «лучшей» конфигурации документ описывает ветку **Qdrant** (раздел 3). Ветка Chroma+BM25 остаётся в коде для экспериментов и исторических сценариев, но не является целевой для этого описания.

**Детали из кодовой базы и конфига.**

- Выбор процессора при индексации: ключ **`indexing.chunker`** в YAML (`markdown` | `semantic` | `unstructured` | **`parent`**); CLI **`python main.py index … --chunker …`** имеет приоритет над YAML ([`_resolve_index_chunker`](main.py), список допустимых значений совпадает).
- Режим **`parent`**: [`ConfigurableProcessor`](src/parsing_and_chunking/configurable_processor.py) + фабрика [`ParentChildHTMLChunker`](src/parsing_and_chunking/chunkers/parent_child_chunker.py); размеры **`parent_document.child_chunk_size`** и **`parent_document.parent_chunk_size`** пробрасываются из конфига в DI ([`di_containers.parent_chunker`](src/di_containers.py)). Перекрытие дочерних чанков (`chunk_overlap`) сейчас **захардкожено** в чанкере (50 символов), не выносится в YAML.
- Оркестратор [`run_indexing`](src/pipelines/indexing/pipeline.py): **`mode=test`** читает URL из **`paths.qa_test_set`** ([`TestSetLoader`](src/util/yaml_parser.py)); **`mode=full`** обходит сайт через **`WebsiteCrawler`** с **`data_source.url`** и **`data_source.max_depth`** (и опционально **`sitemap_only`**).
- Полный цикл краулера описан в конфиге в блоке **`data_source`** (тип `web`, стартовый URL факультета и глубина обхода).

---

## 3. Qdrant: как устроен поиск

### 3.1 Зачем Qdrant

В проекте используется **гибридный** режим Qdrant через `langchain_qdrant`: одновременно плотный (dense) вектор запроса/документа и разреженный (sparse) сигнал по тексту. Это снижает риск пропуска точных терминов (ФИО, аббревиатуры), которые pure dense может смазать.

### 3.2 Индексация в Qdrant

Функция `_index_qdrant` в [pipeline.py](src/pipelines/indexing/pipeline.py): документы и их dense/sparse представления записываются в коллекцию с именем из `retrievers.qdrant.collection_name`. Имена векторных полей **`dense`** и **`sparse`** должны совпадать с теми, что использует ретривер при запросах.

Эмбеддинги документов берутся из конфигурации `embedding_model`; для семейства моделей с префиксами query/passage используется обёртка, чтобы префиксы применялись при эмбеддинге, а сохранённый текст чанка оставался без артефактов префикса ([E5QueryEmbeddings](src/retrievers/e5_query_embeddings.py)).

### 3.3 Ретривер при запросе

Фабрика [create_qdrant_retriever](src/retrievers/qdrant_retriever.py):

- Строит dense-эмбеддинги запроса (с теми же правилами, что при индексации).
- Подключает sparse через FastEmbed (`Qdrant/bm25`).
- Создаёт `QdrantVectorStore` с `RetrievalMode.HYBRID`.
- Возвращает LangChain-retriever с `search_kwargs.k = retrievers.qdrant.search_k`.

Подключение к серверу: хост из переменной окружения `QDRANT_HOST` или из YAML, порт из конфига.

### 3.4 Опциональный HyDE

Если в конфиге включён HyDE и передана LLM, запросная часть dense может идти через [HyDEQueryEmbeddings](src/retrievers/hyde_retriever.py): модель генерирует короткий гипотетический ответ, который затем эмбеддится как запрос. В типичной боевой конфигурации HyDE может быть выключен; механизм остаётся опциональным переключателем.

**Детали из кодовой базы и конфига.**

- Ключи YAML: **`retrievers.active_type: qdrant`**, подблок **`retrievers.qdrant`**: `host`, `port`, **`collection_name`**, **`search_k`** ([`config.yaml`](config/config.yaml)).
- Индексация [`_index_qdrant`](src/pipelines/indexing/pipeline.py): **`QdrantVectorStore.from_documents`** с **`RetrievalMode.HYBRID`**, имена полей **`vector_name="dense"`** и **`sparse_vector_name="sparse"`** (должны совпадать с [`create_qdrant_retriever`](src/retrievers/qdrant_retriever.py)); коллекция при записи создаётся заново (**`force_recreate=True`**).
- Sparse при индексации и на запросе: **`FastEmbedSparse(model_name="Qdrant/bm25")`**.
- Подключение к серверу при индексации и в ретривере: **`QDRANT_HOST`** из окружения иначе **`retrievers.qdrant.host`**; порт из YAML ([`_index_qdrant`](src/pipelines/indexing/pipeline.py), [`create_qdrant_retriever`](src/retrievers/qdrant_retriever.py)).
- Если в имени **`embedding_model.name`** есть подстрока **`e5`**, dense оборачивается в [`E5QueryEmbeddings`](src/retrievers/e5_query_embeddings.py); для passage при индексации дополнительно вызывается **`_apply_e5_passage_prefix`** ([`_index_qdrant`](src/pipelines/indexing/pipeline.py)).
- HyDE в DI: провайдер **`hyde_llm`** в [`di_containers.py`](src/di_containers.py) строится только при **`hyde.enabled: true`** и наличии блока **`hyde.llm`**; переопределение из CLI: **`--hyde on|off`** на подкомандах `retrieve` / `answer` / `test` ([`main.py`](main.py)).

---

## 4. Parent-document retrieval после Qdrant

Класс [ParentDocumentRetriever](src/retrievers/parent_document_retriever.py) оборачивает **базовый** ретривер (например, Qdrant):

1. Вызывает базовый ретривер — получает список **дочерних** документов.
2. Для каждого ребёнка читает `parent_id` из метаданных.
3. Если для `parent_id` есть запись в pickle-docstore, в результат подставляется **родительский** документ (полный текст секции); родители дедуплицируются по `parent_id`.
4. Если родителя нет, остаётся текст ребёнка; дополнительный дедуп по хешу контента.

Подключение обёртки в DI описано в `_wrap_with_parent_retriever` в [di_containers.py](src/di_containers.py): включается, когда `parent_document.enabled: true`.

**Итог:** семантический поиск остаётся «мелким», а в LLM попадают более широкие связные блоки — без необходимости хранить огромные вектора для каждого родителя отдельно.

**Детали из кодовой базы и конфига.**

- Включение и путь к pickle: **`parent_document.enabled`**, **`parent_document.docstore_path`** (дефолт в коде обёртки совпадает с типичным значением в YAML — см. [`_wrap_with_parent_retriever`](src/di_containers.py)).
- Запись docstore выполняется в [`run_indexing`](src/pipelines/indexing/pipeline.py) только если включён parent и собран непустой список родителей после обхода URL.
- Расположение в конвейере DI: после **`providers.Selector`** (Chroma/Qdrant), до **`create_final_retriever`** ([`di_containers.base_retriever`](src/di_containers.py)).

---

## 5. Реранкер

После получения набора документов (уже родительских, если включён parent-retrieval) может применяться **Cross-Encoder** ([rerankers](src/retrievers/rerankers.py)), обёрнутый в LangChain `ContextualCompressionRetriever`: модель попарно оценивает релевантность «запрос–документ» и отбирает топ-N (`retrievers.reranker.top_n`). Это дороже по времени, чем один только векторный поиск, но повышает качество финального контекста.

Включение и имя модели реранкера задаются в YAML (секция `retrievers.reranker`).

**Детали из кодовой базы и конфига.**

- Фабрика [`create_reranker`](src/retrievers/rerankers.py): при **`retrievers.reranker.enabled: false`** возвращает **`None`** и реранкинг пропускается; иначе **`HuggingFaceCrossEncoder`** + LangChain **`CrossEncoderReranker`** с **`top_n`** из того же блока YAML.
- Переменная окружения **`RAG_RERANKER_MODEL`** переопределяет **`retrievers.reranker.model`** ([`_apply_rag_stack_env_overrides`](main.py)).
- В [`create_final_retriever`](src/pipelines/rag/pipeline.py) при наличии компрессора строится **`ContextualCompressionRetriever`** (при включённом **`rag_pipeline.stage_timing_logs`** может оборачиваться в timed-версию из [`timed_wrappers`](src/pipelines/rag/timed_wrappers.py)).

---

## 6. Классификация запросов (семантический роутинг)

Маршрутизация определяет, нужен ли поиск по базе знаний или достаточно ответа без RAG.

### 6.1 Классы маршрута

Тип метки ([router.py](src/pipelines/routing/router.py)): `RouteLabel = "smalltalk" | "direct_link" | "rag"`.

| Класс | Назначение |
|--------|------------|
| **smalltalk** | Приветствия, благодарности, прощания, общие фразы без запроса фактов о факультете; по промпту могут также относиться сюда абстрактные вопросы не про ФПМИ (точное правило задаётся текстом промпта классификатора в [prompts.py](src/config/prompts.py)). |
| **direct_link** | Запрос ссылки, сайта, расписания в смысле «куда зайти», официальный сайт и т.п. |
| **rag** | Фактические вопросы о факультете, поступлении, правилах и уточнения по уже обсуждаемым фактам — требуется поиск по базе знаний. |

Результат маршрутизации — `RoutingDecision`: флаг `use_rag`, опционально заготовленный текст ответа для простых шаблонов, метка `non_rag_label`, флаг `use_llm_for_reply` (генерировать ли ответ через LLM с историей или отдать статический текст).

### 6.2 Режимы работы классификатора

Включается секцией `semantic_routing` в конфиге. Если `enabled: false`, используется [PassthroughSemanticRouting](src/pipelines/routing/router.py): всегда `rag`.

- **`method: regex`** — [RegexSemanticRouting](src/pipelines/routing/router.py): быстрые эвристики. Сначала проверяются паттерны «ссылка / расписание» (`_DIRECT_HINTS`), затем строгое совпадение коротких фраз приветствия/благодарности (`_SMALLTALK_STRICT`). Всё остальное — `rag`.

- **`method: llm`** — [LlmSemanticRouting](src/pipelines/routing/router.py): промпт из `ROUTER_SYSTEM_PROMPT` / `ROUTER_HUMAN_PROMPT`, вывод одной метки, нормализация через `_normalize_llm_route`. При таймауте или ошибке — безопасный fallback в `rag`.

Шаблонные ответы для smalltalk/direct_link задаются в конфиге или используются дефолты в коде роутера.

**Детали из кодовой базы и конфига.**

- Блок **`semantic_routing`**: **`enabled`**, **`method`** (`regex` | **`llm`**), **`use_llm_reply`** (ветка без RAG может идти в **`chat_only_chain`** с историей), **`timeout_seconds`**, тексты **`smalltalk_reply`** / **`direct_link_reply`**, подблок **`llm`** (`type`, `model`, `temperature`) — см. [`config.yaml`](config/config.yaml).
- Фабрика [`create_semantic_routing_service`](src/pipelines/routing/router.py): при **`semantic_routing.enabled: false`** — **`PassthroughSemanticRouting`** (всегда RAG с **`use_rag=True`**).
- В Telegram-хендлере [`question_handler`](src/tg_bot/handlers/common.py) сначала **`await semantic_routing_service.route(text)`**; при **`use_rag=False`** либо статический **`decision.answer`**, либо при **`use_llm_for_reply`** вызов **`chat_only_chain`** с **`non_rag_label`** в входном словаре.
- Переменная **`RAG_ROUTING_MODEL`** меняет **`semantic_routing.llm.model`** ([`main.py`](main.py)).

---

## 7. Контекст диалога (ReadOnlyPostgresHistory и Summarizer)

«Менеджер контекста» в коде реализован связкой **PostgreSQL + LangChain BaseChatMessageHistory**, без отдельного класса с именем ContextManager.

### 7.1 Хранение

Сессии и пары «вопрос–ответ» сохраняются репозиториями бота (см. [AnswerRepository](src/tg_bot/repositories/), [SessionRepository](src/tg_bot/repositories/)). Ключ изоляции пользователя — **`session_id`**, пробрасываемый в LangChain через `configurable.session_id` при вызове цепочки.

### 7.2 Подача истории в промпт

Класс [ReadOnlyPostgresHistory](src/tg_bot/db/history.py):

- Не хранит сообщения в памяти процесса как источник истины; при каждом запросе асинхронно подгружает данные из БД (`aget_messages`).
- **Без включённой памяти (`memory.enabled: false`)** — последние `window_size` пар вопрос–ответ как череда `HumanMessage` / `AIMessage`.

- **С включённой памятью (`memory.enabled: true`, тип `summary_window`)** и наличии `session_repo` + `summarizer`:
  - Если записей меньше `summarization_threshold`, берётся только хвост из `window_size` пар.
  - Иначе читается или генерируется **summary** всего диалога; при первой генерации результат пишется в сессию через `session_repo.update_summary`.
  - В список сообщений добавляется `SystemMessage` с текстом резюме, затем последние пары из окна.

Суммаризация выполняется [SummarizerService](src/tg_bot/services/summarizer.py) по промпту из [prompts.py](src/config/prompts.py); вызов обёрнут в таймаут.

Добавление новых сообщений в историю LangChain через `add_message` намеренно заглушено: персистентность обеспечивается хендлерами бота после генерации ответа.

**Детали из кодовой базы и конфига.**

- Блок **`memory`**: **`enabled`**, **`type`** (`summary_window` | `window`), **`window_size`**, **`summarization_threshold`**, **`summary_llm`** (отдельный подконфиг для `get_llm_from_config`), **`summary_timeout_seconds`** — [`config.yaml`](config/config.yaml).
- После ответа хендлер вызывает **`answer_service.save_answer(session_id, question, bot_answer)`** ([`common.question_handler`](src/tg_bot/handlers/common.py)); репозитории — [`AnswerRepository`](src/tg_bot/repositories/), [`SessionRepository`](src/tg_bot/repositories/).
- История для LangChain ключуется **`RunnableWithMessageHistory`** и **`configurable.session_id`** (тот же `session_id`, что из **`session_service.get_or_create_active_session`**).
- Суммаризатор в DI: **`SummarizerService`** с LLM из **`memory.summary_llm`** и таймаутом из конфига ([`di_containers.summarizer_service`](src/di_containers.py)); промпт суммаризации — в [`src/config/prompts.py`](src/config/prompts.py).
- **`RAG_SUMMARY_MODEL`** в env переопределяет **`memory.summary_llm.model`**.

---

## 8. Цепочка RAG: из каких шагов состоит

Оркестрация в [create_rag_chain](src/pipelines/rag/pipeline.py) и обёртка [RunnableWithMessageHistory](https://python.langchain.com/) для подстановки `chat_history`.

### 8.1 History-aware ретривер

Цепочка `create_history_aware_retriever` (LangChain): на вход подаются текущий ввод пользователя и история чата; LLM получает промпт контекстуализации ([CONTEXTUALIZE_Q_SYSTEM_PROMPT](src/config/prompts.py)) и переформулирует последний вопрос в **самостоятельный поисковый запрос** (разрешение местоимений и отсылок к предыдущим репликам без изменения фактов из базы).

Если история пуста, переформулирование может быть пропущено (в коде есть ветки с логированием пропуска).

### 8.2 Извлечение документов

Переформулированный (или исходный) запрос передаётся в финальный ретривер из DI:

1. Базовый поиск — Qdrant hybrid (`search_k` из конфига).
2. При `parent_document.enabled` — замена детей на родителей из docstore.
3. При включённом реранкере — сжатие до `top_n` документов.

Тайминги отдельных стадий могут логироваться через обёртки в [timed_wrappers.py](src/pipelines/rag/timed_wrappers.py) и конфиг `rag_pipeline.stage_timing_logs`.

### 8.3 Генерация ответа

`create_stuff_documents_chain`: документы сериализуются в строку **`context`**, затем собирается чат из:

1. Системное сообщение с блоками «База знаний», инструкции и переменная `{context}` ([QA_SYSTEM_PROMPT](src/config/prompts.py)).
2. Плейсхолдер истории `chat_history`.
3. Последнее пользовательское сообщение по шаблону [QA_HUMAN_PROMPT](src/config/prompts.py) с явным заголовком текущего вопроса.

Опционально при `rag_pipeline.save_prompts.enabled` полный промпт пишется в файлы под `output/prompts/` для отладки.

Ответ парсится как текст и возвращается пользователю; сохранение в БД выполняется слоем Telegram-хендлеров.

### 8.4 Ветка без RAG

При классификации в smalltalk/direct_link собирается [create_chat_only_chain](src/pipelines/rag/pipeline.py): системный промпт выбирается по метке (`CHAT_ONLY_SMALLTALK_SYSTEM` или `CHAT_ONLY_DIRECT_SYSTEM`), далее история и ввод пользователя, генерация тем же провайдером LLM, что и для RAG.

**Детали из кодовой базы и конфига.**

- Порядок в боевом сообщении Telegram ([`question_handler`](src/tg_bot/handlers/common.py)): регистрация пользователя → **`session_id`** → индикатор «печатает» → **роутинг** → при RAG **`rag_chain.ainvoke({"input": text}, config={"configurable": {"session_id": …}, "callbacks": [ProfilingCallbackHandler()]})`** → сохранение ответа; при отсутствии **`ainvoke`** у цепочки — fallback на синхронный **`invoke`** (с предупреждением в логе о блокировке event loop).
- Ветка **`chat_only_chain`** использует тот же **`session_id`** и колбэки; при ошибке генерации подставляется шаблон из решения роутера или нейтральная строка про базу знаний.
- Наблюдаемость: **`rag_pipeline.stage_timing_logs.enabled`** (функция **`stage_timing_logs_enabled`** в [`pipeline.py`](src/pipelines/rag/pipeline.py)) включает **`TimedRetrievalOnlyRetriever`** / **`TimedContextualCompressionRetriever`** в [`create_final_retriever`](src/pipelines/rag/pipeline.py) и заменяет стандартный history-aware ретривер на **`_create_history_aware_retriever_with_timing`**: там **`RunnableBranch`** обходит переформулировку запроса при «пустой» истории и пишет **`[TIMING] stage=reformulation elapsed=0.00s (skipped; empty chat_history)`**. Отдельно **`RAG_TIMING_LOGS=0`** в окружении не выключает обёртки, но не поднимает уровень логгеров **`src.pipelines.rag.pipeline`** и **`timed_wrappers`** до **`INFO`** в [`main.py`](main.py), поэтому строки **`[TIMING]`** в консоли могут не появляться при **`logging.WARNING`** по умолчанию.
- Отладочные промпты: при **`rag_pipeline.save_prompts.enabled`** функция **`_save_prompt_to_file`** пишет файлы в каталог **`output/prompts/`** (путь зашит в коде, не из `paths.output_dir`).
- **`create_retrieval_chain`** (LangChain) связывает history-aware ретривер, **`create_stuff_documents_chain`** и парсер ответа; та же LLM-инстанция, что собрана по **`LLM_PROVIDER`** + **`providers`**, используется и для контекстуализации вопроса, и для финальной генерации ([`create_rag_chain`](src/pipelines/rag/pipeline.py)).

---

## 9. Работа с LLM в целом

### 9.1 Выбор провайдера и параметров

Функция [get_llm_from_config](src/pipelines/rag/pipeline.py) по блоку из конфига создаёт экземпляр:

- **Ollama** — модель, `base_url` из `OLLAMA_HOST`, температура; при наличии поля **`num_ctx`** оно передаётся в клиент как размер контекстного окна для запросов генерации (важно для длинных RAG-промптов).

- **YandexGPT** — ключ из окружения или конфига.

Провайдер основной генерации задаётся переменной окружения **`LLM_PROVIDER`** (например `ollama`), блок выбирается из `providers.*` в YAML.

Один и тот же фабричный метод используется для основной цепочки ответа, контекстуализации запроса, роутера в режиме LLM, суммаризации, судей evaluation и опционально HyDE — но с **разными** подконфигами (отдельные секции YAML: `hyde.llm`, `semantic_routing.llm`, `memory.summary_llm`, `evaluation_metrics.judge_llm`).

### 9.2 Переопределения через окружение

В [main.py](main.py) функция `_apply_rag_stack_env_overrides` подставляет модели из переменных `RAG_*` (эмбеддинг, основная Ollama-модель, реранкер, судья, роутинг, summary, HyDE, evaluation embedding). Отдельно поддерживается **`RAG_OLLAMA_NUM_CTX`** для принудительной установки окна контекста без правки YAML.

### 9.3 Промпты

Все текстовые инструкции для LLM сведены в [src/config/prompts.py](src/config/prompts.py): RAG QA, контекстуализация запроса, чат без RAG, роутинг, суммаризация, HyDE, промпты LLM-судей evaluation. Это упрощает ревью единого стиля ответов и A/B-тестирование формулировок.

### 9.4 Асинхронность

Обработчик Telegram использует `await rag_chain.ainvoke(...)` где возможно; таймауты для судей evaluation задаются в конфиге **`evaluation_metrics`** (поле **`timeout_seconds`**). LangChain-провайдеры Ollama интегрированы так, чтобы асинхронные вызовы цепочки не блокировали event loop без необходимости.

**Детали из кодовой базы и конфига.**

- Основной провайдер ответа задаётся блоком **`providers`** в YAML (часто якорь **`default_model`** для переиспользования имён моделей); переменная **`LLM_PROVIDER`** выбирает, какой подблок читает **`get_llm_from_config`** при сборке «главной» модели для RAG и для **`create_chat_only_chain`** ([`pipeline.py`](src/pipelines/rag/pipeline.py)).
- Отдельные вызовы LLM используют **разные** YAML-блоки: **`hyde.llm`**, **`semantic_routing.llm`**, **`memory.summary_llm`**, **`evaluation_metrics.judge_llm`** — каждый совместим с тем же **`get_llm_from_config`** ([`di_containers`](src/di_containers.py)).
- Eval: в контейнере создаются **`FaithfulnessEvaluator`**, **`RelevanceEvaluator`**, **`ReferenceSimilarityEvaluator`** с **`evaluation_metrics.timeout_seconds`** ([`di_containers`](src/di_containers.py)); оркестрация прогонов — [`TestPipelineRunner`](src/evaluation/runner.py) (CLI **`python main.py test`** и режим **`answer`**); сценарный матричный режим — **`python main.py test-matrix`** ([`matrix_runner`](src/evaluation/matrix_runner.py)); вывод отчётов и трассировок ориентируется на **`paths.output_dir`** в конфиге; лёгкие эмбеддинги для части метрик — ключ **`evaluation_model`** в YAML (**`RAG_EVAL_EMBEDDING_MODEL`** в env).
- Промпты судей и прочих LLM-шагов сведены в [`src/config/prompts.py`](src/config/prompts.py) рядом с RAG/роутингом/HyDE.

---

## 10. Связанные артефакты документации

- Высокоуровневая блок-схема без деталей DI: [docs/Архитектура/Диаграммы/architecture_high_level.md](docs/Архитектура/Диаграммы/architecture_high_level.md).
- Расширенная схема с DI и evaluation на диаграмме: [docs/Архитектура/Диаграммы/architecture.md](docs/Архитектура/Диаграммы/architecture.md).
- Запуск, CLI и обзор репозитория: [README.md](README.md).
- Спецификация спринтов и дорожная карта (исторический контекст развития): [docs/Планы и идеи/Дорожная карта и техзадание Python-периода.md](<../Планы и идеи/Дорожная карта и техзадание Python-периода.md>), [docs/Планы и идеи/Дорожная карта и техзадание Python-периода — вариант Gemini.md](<../Планы и идеи/Дорожная карта и техзадание Python-периода — вариант Gemini.md>).
- Черновики отчётов и аудита кода в корне репозитория (при наличии): `REPORT.md`, `docs/Python-версия/Аудит кода Python-версии.md` — дополняют этот документ, но могут устаревать быстрее, чем конфиг и основной код.

---

*Документ отражает состояние кодовой базы на момент составления; при изменении конфигурации или модулей имеет смысл синхронизировать этот файл с актуальными путями и ключами YAML.*
