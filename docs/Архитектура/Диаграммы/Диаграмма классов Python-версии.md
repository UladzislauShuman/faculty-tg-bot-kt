# Диаграмма классов — текущее состояние (Python)

Снимок реальной кодовой базы на 2026-08-02 (см. `docs/Архитектура/План модульности архитектуры.md` за анализом). Это отправная точка для перевода на Kotlin — не редактируется, служит источником для `docs/Архитектура/Диаграммы/Диаграмма классов Kotlin-версии.md`.

Условные обозначения: `<<interface>>` — реальный контракт (Protocol/ABC), `<<factory fn>>` — не класс, а функция-фабрика (текущий стиль LangChain-кода), пунктирная стрелка с `..>` — "создаёт/использует", сплошная с `<|..` — "реализует интерфейс".

```mermaid
classDiagram
    %% ===================== ИНТЕРФЕЙСЫ (реально существуют) =====================
    class DataSourceProcessor {
        <<interface>>
        +process(source: str) List~Document~
    }
    class ChunkerInterface {
        <<interface>>
        +chunk(document: Document) List~Document~
    }
    class BaseRetriever {
        <<interface, LangChain>>
        +invoke(query: str) List~Document~
    }
    class SemanticRoutingPort {
        <<Protocol>>
        +route(text: str) RoutingDecision
    }

    %% ===================== ЗАГРУЗКА И ЧАНКИНГ ДАННЫХ =====================
    class MarkdownProcessor {
        -http: requests.Session
        +process(source) List~Document~
    }
    class ConfigurableProcessor {
        -chunker: ChunkerInterface
        +process_with_parents(source) List~Document~
    }
    class UnstructuredProcessor {
        +process(source) List~Document~
    }
    DataSourceProcessor <|.. MarkdownProcessor
    DataSourceProcessor <|.. ConfigurableProcessor
    DataSourceProcessor <|.. UnstructuredProcessor
    ConfigurableProcessor o--> ChunkerInterface : delegates chunking

    class ParentChildHTMLChunker
    class SemanticHtmlChunker
    class AdvancedHtmlChunker
    class HtmlContextChunker
    ChunkerInterface <|.. ParentChildHTMLChunker
    ChunkerInterface <|.. SemanticHtmlChunker
    ChunkerInterface <|.. AdvancedHtmlChunker
    ChunkerInterface <|.. HtmlContextChunker

    class WebsiteCrawler {
        <<не через DI — прямая инстанциация>>
        +crawl(url, max_depth) List~str~
    }

    %% ===================== ИНДЕКСАЦИЯ (запись в базу знаний) =====================
    class run_indexing {
        <<orchestrator function>>
        +run(config, mode)
    }
    class index_chroma_bm25 {
        <<factory fn, no shared interface>>
    }
    class index_qdrant {
        <<factory fn, no shared interface>>
    }
    run_indexing ..> WebsiteCrawler : enumerates URLs
    run_indexing ..> DataSourceProcessor : parses pages
    run_indexing --> index_chroma_bm25 : if/elif active_type
    run_indexing --> index_qdrant : if/elif active_type
    note for index_chroma_bm25 "Нет общего write-интерфейса —\nвыбор через if/elif, не Selector\n(в отличие от чтения). См. план §B."

    %% ===================== RETRIEVAL (чтение из базы знаний) =====================
    class ChromaBm25RetrieverFactory {
        <<factory fn>>
        +create_chroma_bm25_retriever(config) BaseRetriever
    }
    class QdrantRetrieverFactory {
        <<factory fn>>
        +create_qdrant_retriever(config) BaseRetriever
    }
    class E5QueryEmbeddings {
        +embed_query(text) vector
        +embed_documents(texts) vector[]
    }
    class AsyncEnsembleRetriever {
        +invoke(query) List~Document~
    }
    class HydeRetriever {
        -executor: ThreadPoolExecutor
        +invoke(query) List~Document~
    }
    BaseRetriever <|.. AsyncEnsembleRetriever
    BaseRetriever <|.. HydeRetriever
    ChromaBm25RetrieverFactory ..> E5QueryEmbeddings : builds own instance
    QdrantRetrieverFactory ..> E5QueryEmbeddings : builds own instance (дублирование!)
    ChromaBm25RetrieverFactory ..> AsyncEnsembleRetriever : wraps BM25+dense
    note for E5QueryEmbeddings "Строится вручную в 3 местах\n(chroma_bm25, qdrant, indexing) —\nглавный источник дублирования. План §A."

    %% ===================== SEMANTIC ROUTING (образцовый модуль) =====================
    class PassthroughSemanticRouting {
        <<null object>>
        +route(text) RoutingDecision(use_rag=true)
    }
    class RegexSemanticRouting
    class LlmSemanticRouting
    SemanticRoutingPort <|.. PassthroughSemanticRouting
    SemanticRoutingPort <|.. RegexSemanticRouting
    SemanticRoutingPort <|.. LlmSemanticRouting
    note for PassthroughSemanticRouting "Уже соответствует видению:\nвыключается через config без правок\nв другом коде. Образец для остального."

    %% ===================== RAG-ПАЙПЛАЙН (сегодня — монолит) =====================
    class create_rag_chain {
        <<monolithic factory fn, 100+ строк>>
        +build(config, llm, retriever) Runnable
    }
    class create_chat_only_chain {
        <<дублирует create_rag_chain>>
    }
    class create_final_retriever {
        <<wraps with reranker>>
    }
    create_rag_chain ..> BaseRetriever : retrieval step
    create_rag_chain ..> create_final_retriever : optional rerank wrap
    create_rag_chain ..> SemanticRoutingPort : consumed by handler, not chain itself
    note for create_rag_chain "if timing or save_prompts: ветвление\nвнутри монолита, дублирует логику\nс create_chat_only_chain. План §C."

    %% ===================== DI-КОНТЕЙНЕР =====================
    class Container {
        <<DeclarativeContainer, плоский, 1 файл>>
        +retriever: Selector
        +semantic_routing_service: Factory
        +rag_chain: Factory
        +data_processor: Factory
    }
    Container ..> BaseRetriever : Selector(active_type)
    Container ..> SemanticRoutingPort : provides
    Container ..> create_rag_chain : provides
    Container ..> DataSourceProcessor : provides
    note for Container "Один плоский контейнер на всё —\nнет границ indexing/RAG/routing.\nПлан §D."
```

## Что важно унести в Kotlin-версию

1. `SemanticRoutingPort` + null-object — единственный модуль, который уже полностью соответствует целевому видению. Переносить как эталон.
2. `DataSourceProcessor`/`ChunkerInterface` — сигнатуры уже source-agnostic, переносить как есть.
3. Дублирование `E5QueryEmbeddings`, отсутствие write-интерфейса, монолитный `create_rag_chain`, плоский `Container` — это то, что в Kotlin-версии сразу делаем правильно, а не переносим как баг.
