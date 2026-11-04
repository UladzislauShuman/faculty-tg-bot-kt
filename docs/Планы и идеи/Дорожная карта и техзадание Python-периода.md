# FPMI RAG Bot: Tech Spec & Roadmap

Данный документ описывает текущее состояние архитектуры (Baseline) и детализирует
атомарные шаги для будущих спринтов. Разработка ведётся по методологии
**Spec-Driven Development**.

**Правило атомарности:** один шаг = один коммит. Шаг считается выполненным только
при прохождении полного чек-листа (Definition of Done). Нельзя переходить к
следующему шагу, не закрыв предыдущий.

---

## 0. Свод правил для Агента (Agent Code Contract)

Следующие правила являются обязательными и применяются к каждому шагу каждого спринта.

### 0.1 Async-First

- Все публичные методы сервисов, репозиториев и evaluators, взаимодействующие с I/O
(БД, LLM, сеть), должны быть `async def`.
- Синхронные заглушки допустимы только в `add_message` / `clear` в
`BaseChatMessageHistory` (контракт LangChain требует их наличия).
- Использовать `await chain.ainvoke(...)` везде вместо `chain.invoke(...)`.

### 0.2 DI-First

- Зависимости НИКОГДА не инстанциируются внутри бизнес-логики.
- Все новые классы регистрируются в `src/di_containers.py` через `providers.Factory`
или `providers.Singleton`.
- `os.getenv(...)` допускается только в `src/pipelines/rag/pipeline.py::get_llm_from_config`
и в точке входа `main.py`.

### 0.3 Type Hints & Error Handling

- Все публичные функции и методы — полные аннотации типов.
- Каждый вызов LLM — в `try/except` с явным fallback.
- `asyncio.wait_for(..., timeout=N)` обязателен для каждого LLM-вызова.

### 0.4 Config-Driven Experiments

- Включение/отключение любой фичи — через `config.yaml`.
- Флаг `enabled: true/false` в каждой новой секции конфига.

### 0.5 No Rewrite Policy

- Запрещено переписывать файлы целиком. Только хирургические изменения.

### 0.6 Sprint Evaluation Gate (новое правило)

Каждый спринт обязан завершаться измерением **всех четырёх** метрик:

```
Hit Rate | Avg Faithfulness | Avg Relevance | Avg Latency
```

Результат фиксируется в **Сводной таблице прогресса** (§2). Шаг закрывается
только при наличии заполненной строки в таблице.

### 0.7 Abort Criteria

Каждый спринт содержит явные критерии отмены. Если критерий срабатывает —
фича откатывается через конфиг (`enabled: false`), sprint помечается
**ABORTED**, следующий начинается без этого изменения.

---

## 1. Текущее состояние системы (Baseline)

### Архитектура

- **DI:** `dependency_injector`, всё собирается в `src/di_containers.py`.
- **Конфигурация:** `config/config.yaml` — единая точка экспериментов.
- **Сборка:** Docker + `uv` + CPU-версии PyTorch.

### Retrieval Pipeline

- Dense: `ChromaDB` + `intfloat/multilingual-e5-small`
- Sparse: `BM25` с NLTK Snowball Stemmer
- Hybrid: `EnsembleRetriever` (RRF, веса `0.7/0.3`)
- Reranker: `DiTy/cross-encoder-russian-msmarco` (`top_n=5`, после Sprint 5.1)
- Альтернатива: Qdrant (native hybrid)

### Chunking

- `SemanticHTMLChunker`, `MarkdownProcessor`, `UnstructuredProcessor`
- Лимит 1000 символов (умещается в окно Cross-Encoder)

### Метрики Baseline (Pivot-ревью, апрель 2026)


| Метрика              | Значение      | Цель   |
| -------------------- | ------------- | ------ |
| **Hit Rate**         | 70%           | ≥ 88%  |
| **Avg Faithfulness** | не измерялась | ≥ 0.80 |
| **Avg Relevance**    | не измерялась | ≥ 0.80 |
| **Latency (avg)**    | 18s           | ≤ 12s  |


> **Цель по Latency ужесточена с 15s до 12s.** 15s — это всё ещё плохой UX
> для Telegram-бота. 12s — субъективная граница «ожидаемо медленно».

### Диагностика Hit Rate (4 причины «миссов»)

1. **Semantic Gap** — `e5-small` плохо сближает вопрос и ответ на русском
  университетском домене.
2. **Recall Ceiling** — `search_k=5` → максимум 10 кандидатов для реранкера;
  правильный документ может быть на 11-м месте.
3. **Фрагментированные чанки** — строки таблиц без родительского контекста.
4. **Vocabulary Mismatch** — аббревиатуры, синонимы, числа-слова не
  покрываются Snowball Stemmer.

### Диагностика Latency (декомпозиция 18s)

Эмпирическая оценка по коду (точные цифры — Sprint 4):


| Этап                                              | Оценочное время | Файл                |
| ------------------------------------------------- | --------------- | ------------------- |
| Reformulation LLM (history_aware)                 | ~5s             | `pipeline.py:139`   |
| Chroma vector search (k=5)                        | ~0.5s           | `chroma_bm25.py:34` |
| BM25 search (k=5)                                 | ~0.1s           | `chroma_bm25.py:48` |
| CrossEncoder reranker (до 40 кандидатов при k=20) | ~1.5s*          | `rerankers.py:19`   |
| LLM Generation                                    | ~10s            | `pipeline.py:144`   |
| **Итого**                                         | **~18s**        |                     |


**Критический вывод:** `create_history_aware_retriever` вызывает Llama 3.1
перед каждым поиском — **даже когда `chat_history=[]`** (первый вопрос в сессии).
Это 5s накладных расходов, которые можно убрать одной проверкой.
При `search_k=20` CrossEncoder получит до 40 кандидатов и может добавить ещё
+3–5s без оптимизации — то есть Sprint 5 **потенциально ухудшает Latency**.

### Технический долг (закрыто)

- Sprint 2: LLM-as-a-Judge (Faithfulness, Relevance).
- Sprint 3: Summary Window Memory, `rag_bot_sessions.summary`.

---

## 2. Сводная таблица прогресса

Заполняется после каждого спринта. Является единственным источником правды
о реальном прогрессе системы.


| Sprint   | Изменение                              | Hit Rate                                                                    | Faithfulness | Relevance | Latency |
| -------- | -------------------------------------- | --------------------------------------------------------------------------- | ------------ | --------- | ------- |
| Baseline | —                                      | 70%                                                                         | —            | —         | 18s     |
| Sprint 4 | Profiling + Latency Opt                | *после gate 4.4*                                                            | *…*          | *…*       | *…*     |
| Sprint 5 | Quick Wins (k=20, top_n=5, hybrid A/B) | 70.40% · см. `[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)` | 0.91         | 0.72      | 18.4s   |
| Sprint 6 | HyDE                                   | __%                                                                         | __           | __        | __s     |
| Sprint 7 | Parent Doc Retrieval                   | __%                                                                         | __           | __        | __s     |
| Sprint 8 | Query Normalization                    | __%                                                                         | __           | __        | __s     |


**Примечание Sprint 6:** в репозитории реализованы HyDE для **Chroma+B25** и **Qdrant hybrid** (dense только), DI, CLI `--hyde on|off` ([`main.py`](main.py): `test`, `answer`, `retrieve`), [`test.sh`](test.sh) (`RAG_HYDE` / интерактив), сценарии матрицы `chroma_bm25_hyde` и `qdrant_hyde` в [`config/config.yaml`](config/config.yaml); блок **HyDE** в `output/trace_*.md` и [`src/retrievers/hyde_trace_context.py`](src/retrievers/hyde_trace_context.py); опциональные логи `hyde.verbose_console` / `HYDE_CONSOLE=1`. Инженерная часть Sprint 6 в коде закрыта; **числовая строка таблицы Sprint 6** — после полного прогона **gate 6.6**.

**Примечание Sprint 4:**
Числа в строке таблицы — после полного прогона шага 4.4; скопируйте Hit Rate, Faithfulness, Relevance, Avg Latency из `output/report_*.md` / stdout.

**Примечание Sprint 5:** инженерная часть закрыта (конфиг + `scripts/` + runbook).
Строка таблицы выше заполнена из последнего **завершённого** gate-отчёта (путь и дата — в `[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)`); после нового полного прогона обновите числа из свежего `output/report_*.md`.

---

## Sprint 2: Advanced Evaluation (LLM-as-a-Judge) ✅

**Выполнено (шаги 2.1–2.11):** `EvalScore`, промпты, `FaithfulnessEvaluator`,
`RelevanceEvaluator`, DI, `runner.py`, wire в `main.py`.

**Документация:**

- [LangChain LCEL](https://python.langchain.com/docs/how_to/lcel_cheatsheet/)
- [Pydantic v2: Field constraints](https://docs.pydantic.dev/2.5/api/fields/)

---

## Sprint 3: Semantic Memory ✅

**Выполнено (шаги 3.1–3.11):** `SummarizerService`, миграция `summary`,
`ReadOnlyPostgresHistory` с Summary Window, DI, E2E сценарии.

**Документация:**

- [LangChain: memory](https://python.langchain.com/docs/how_to/message_history/)
- [Alembic autogenerate](https://alembic.sqlalchemy.org/en/latest/autogenerate.html)

---

## Sprint 4: Latency Profiling & Pipeline Optimization ✅ инженерная часть

**Реализовано в репозитории (инкремент на базе LangChain 0.3.x):**

- **4.1 Тайминг:** `logger.info("[TIMING] stage=…")` для `reformulation`, `retrieval`, `reranker`, `generation` — `[src/pipelines/rag/pipeline.py](src/pipelines/rag/pipeline.py)`, `[src/pipelines/rag/timed_wrappers.py](src/pipelines/rag/timed_wrappers.py)`; флаг `rag_pipeline.stage_timing_logs` в `[config/config.yaml](config/config.yaml)`; в `[main.py](main.py)` уровень `INFO` для этих логгеров (отключить: `RAG_TIMING_LOGS=0`).
- **4.2 Guard / history-aware:** явный `RunnableBranch` при пустой `chat_history` (как в ROADMAP) + лог `reformulation … skipped`; при непустой истории — переформулировка с таймингом. *(В LC 0.3 `create_history_aware_retriever` уже ветвится на пустую историю; здесь то же поведение + обязательные метки в логах.)*
- **4.3 Параллельный гибрид:** `[src/retrievers/async_ensemble_retriever.py](src/retrievers/async_ensemble_retriever.py)` (`AsyncEnsembleRetriever`) — параллельный **sync**-путь `rank_fusion` (Chroma+BM25 в `ThreadPoolExecutor`); подключено из `[src/retrievers/chroma_bm25.py](src/retrievers/chroma_bm25.py)`. Async-путь поиска по-прежнему через `EnsembleRetriever.arank_fusion` (`asyncio.gather`).
- **4.4 Gate:** выполните команду ниже и перенесите метрики в §2; инженерные DoD 4.1–4.3 закрыты по коду и проверке логов (`main.py answer`, блок одиночных вопросов — `[TIMING]` для `retrieval`/`reranker`; полный `rag_chain` — ещё `reformulation` и `generation`).

**Тесты:** если сразу после старта цикл одиночных вопросов не идёт и печатается «Нет результатов…» — удалите файл паузы (по умолчанию `output/pause.flag`, см. `paths.pause_flag` в `[config/config.yaml](config/config.yaml)`).

**Цель:** Понять, куда уходят 18s, и убрать легко устранимые потери **до** того,
как мы начнём добавлять новые LLM-вызовы (HyDE, суммаризация). Без этого спринта
все последующие будут накладывать новые расходы на незафиксированный baseline.

**Почему это Sprint 4, а не позже:** HyDE (Sprint 6) добавляет LLM-вызов перед
поиском. Если мы не уберём паразитный `history_aware` вызов сейчас, то при
`hyde.enabled: true` получим **два** LLM-вызова до генерации и Latency ~25s.

**Abort Criteria:** Не применяется — этот спринт только измеряет и оптимизирует,
не добавляет фич с риском регрессии.

**Документация:**

- [Python time.perf_counter](https://docs.python.org/3/library/time.html#time.perf_counter)
- [asyncio.gather](https://docs.python.org/3/library/asyncio-task.html#asyncio.gather)
- [asyncio.to_thread](https://docs.python.org/3/library/asyncio-task.html#asyncio.to_thread)
- [LangChain: create_history_aware_retriever](https://python.langchain.com/api_reference/langchain/chains/langchain.chains.history_aware_retriever.create_history_aware_retriever.html)
- [LangChain Callbacks (timing)](https://python.langchain.com/docs/concepts/callbacks/)

---

### Шаг 4.1: Инструментация — таймеры по этапам

**Файл:** `src/pipelines/rag/pipeline.py`

Добавить логирование времени каждого этапа через `time.perf_counter()` в
`create_rag_chain`. Цель — получить реальные цифры с конкретного железа,
а не оценки из таблицы выше.

```python
import time, logging
logger = logging.getLogger(__name__)

# Пример обёртки (добавить в нужное место):
t0 = time.perf_counter()
result = await chain.ainvoke(...)
logger.info(f"[TIMING] stage=generation elapsed={time.perf_counter()-t0:.2f}s")
```

Этапы для измерения: `reformulation`, `retrieval`, `reranker`, `generation`.

**Definition of Done:**

- Запуск `python main.py answer -q "Кто декан?"` выводит в лог строки
`[TIMING] stage=X elapsed=Ys` для каждого этапа (при `RAG_TIMING_LOGS` по умолчанию и `stage_timing_logs.enabled: true`).
- Реальные цифры занесены в таблицу §1 «Диагностика Latency» (обновить вручную по свежим логам при необходимости).

---

### Шаг 4.2: Оптимизация — Guard на `history_aware_retriever`

**Файл:** `src/pipelines/rag/pipeline.py`

**Проблема:** `create_history_aware_retriever` вызывает Llama 3.1 для
переформулировки вопроса — даже когда `chat_history=[]`. Это ~5s впустую
на каждый первый вопрос в сессии.

**Решение:** Добавить кастомный `ConditionalHistoryRetriever` — обёртку,
которая пропускает LLM-переформулировку при пустой истории:

```python
from langchain_core.retrievers import BaseRetriever
from langchain_core.callbacks import CallbackManagerForRetrieverRun
from langchain_core.documents import Document
from typing import List

class ConditionalHistoryRetriever(BaseRetriever):
    """
    Вызывает history_aware_retriever только при непустой истории.
    При пустой истории — напрямую вызывает base_retriever.
    Экономия: ~5s на первом сообщении каждой сессии.
    """
    base_retriever: BaseRetriever
    history_aware_retriever: BaseRetriever
    chat_history: list = []

    def _get_relevant_documents(
        self, query: str, *, run_manager: CallbackManagerForRetrieverRun
    ) -> List[Document]:
        if not self.chat_history:
            return self.base_retriever.invoke(query)
        return self.history_aware_retriever.invoke(
            {"input": query, "chat_history": self.chat_history}
        )
```

**Важно:** история должна обновляться в `get_session_history` перед вызовом.
Механизм передачи `chat_history` в ретривер — через closure или дополнительный
параметр в `create_rag_chain`.

**Документация:**

- [LangChain: create_history_aware_retriever](https://python.langchain.com/api_reference/langchain/chains/langchain.chains.history_aware_retriever.create_history_aware_retriever.html)

**Definition of Done:**

- Первый вопрос в новой сессии не вызывает LLM до поиска (проверить
по `[TIMING] stage=reformulation` → `skipped; empty chat_history`).
- Второй вопрос в той же сессии (с историей) по-прежнему проходит
через переформулировку (проверить сценариями / `main.py test scenarios`).
- Hit Rate не снижается (прогон `python main.py test`).
- Latency первого запроса снизилась на ≥3s (зафиксировать после gate 4.4).

---

### Шаг 4.3: Оптимизация — Параллельный запуск Chroma и BM25

**Файл:** `src/retrievers/chroma_bm25.py`

**Проблема:** `EnsembleRetriever` в LangChain выполняет ретриверы
**последовательно** в синхронном режиме. Chroma и BM25 — независимые операции,
их можно запустить параллельно.

**Решение:** Переопределить логику ансамбля через `asyncio.gather`:

```python
import asyncio
from langchain_core.retrievers import BaseRetriever
from langchain_core.documents import Document
from typing import List

class AsyncEnsembleRetriever(BaseRetriever):
    """
    Параллельный запуск нескольких ретриверов через asyncio.gather.
    BM25 не имеет ainvoke, запускается через asyncio.to_thread.
    """
    retrievers: List[BaseRetriever]
    weights: List[float]

    async def _aget_relevant_documents(self, query: str, ...) -> List[Document]:
        tasks = []
        for retriever in self.retrievers:
            if hasattr(retriever, 'ainvoke'):
                tasks.append(retriever.ainvoke(query))
            else:
                tasks.append(asyncio.to_thread(retriever.invoke, query))

        results = await asyncio.gather(*tasks, return_exceptions=True)
        # RRF слияние результатов (аналогично EnsembleRetriever)
        return self._reciprocal_rank_fusion(results, self.weights)
```

**Документация:**

- [asyncio.gather](https://docs.python.org/3/library/asyncio-task.html#asyncio.gather)
- [asyncio.to_thread](https://docs.python.org/3/library/asyncio-task.html#asyncio.to_thread)
- [LangChain EnsembleRetriever source](https://github.com/langchain-ai/langchain/blob/master/libs/langchain/langchain/retrievers/ensemble.py)

**Definition of Done:**

- Chroma и BM25 на **sync** `invoke` запускаются параллельно (`AsyncEnsembleRetriever.rank_fusion`); на `ainvoke` по-прежнему `gather` в базовом `EnsembleRetriever`.
- Результаты идентичны прежнему RRF при тех же весах (регрессионный прогон при необходимости).
- Latency retrieval-этапа снизилась (ожидаемо: с `0.6s` до `0.5s`
при k=5; основная экономия при k=20 в следующем спринте) — зафиксировать по `[TIMING]` после gate.

---

### Шаг 4.4: Measurement — Evaluation Gate Sprint 4

**Команда:**

```bash
docker-compose exec rag-cli python main.py test --chunker=markdown \
  --retriever=hybrid --index-mode=test --force-index
```

Заполнить строку **Sprint 4** в Сводной таблице §2.

**Definition of Done:**

- Все 4 метрики измерены и занесены в §2 (заменить плейсхолдеры в строке Sprint 4).
- Latency ≤ 15s (ожидаемый эффект Guard: −5s от baseline).
- Hit Rate не ниже 70% (регрессии нет).

---

## Sprint 5: Quick Wins (Recall Boost без кода) ✅ инженерная часть

**Цель:** Максимальный прирост Hit Rate через конфиг — без изменений retrieval-кода.

**Статус закрытия:** Шаги **5.1** и инструментарий **5.2–5.4** выполнены в репозитории.
**Числовые метрики** (Hit Rate, Faithfulness, Relevance, Latency) и полная Miss Analysis
заполняются после успешного Docker gate — см.
`[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)` и скопируйте значения в §2.

**Инструменты:**

- Runbook: `[docs/sprint5_runbook.md](docs/sprint5_runbook.md)`
- `scripts/patch_hybrid_weights.py` — смена `hybrid_weights` без правки файла руками
- `scripts/sprint5_ab_compare.sh` — два прогона A/B подряд (восстанавливает **0.7/0.3** в конце)
- `scripts/extract_miss_analysis.py` — черновик таблицы промахов из `output/report_*.md`

**Риск по Latency:** при `search_k=20` CrossEncoder получает до **40** кандидатов — Latency может вырасти; зафиксируйте в gate.

**Abort Criteria:**

- Если Latency после Sprint 5 > 16s при Hit Rate < 75% — вернуть `search_k: 10`.
- Если Hit Rate снизился — немедленно откат и miss analysis.

**Документация:**

- [LangChain EnsembleRetriever](https://python.langchain.com/docs/how_to/ensemble_retriever/)
- [LangChain CrossEncoderReranker](https://python.langchain.com/api_reference/langchain/retrievers/langchain.retrievers.document_compressors.cross_encoder_rerank.CrossEncoderReranker.html)
- [ChromaDB querying](https://docs.trychroma.com/docs/querying-collections/query-and-get)

---

### Шаг 5.1: Увеличение `search_k` и `top_n`

**Файл:** `config/config.yaml`

```yaml
retrievers:
  vector_store:
    search_k: 20        # было: 5
  qdrant:
    search_k: 20        # синхрон с vector_store при active_type: qdrant
  reranker:
    enabled: true
    top_n: 5            # было: 3
```

**Definition of Done:**

- Конфиг обновлён (`search_k` / `top_n`; для Qdrant — `search_k` тоже 20).
- `docker compose exec rag-cli python main.py retrieve -q "Кто декан факультета?"` — до **5** документов после реранкера (`[docs/sprint5_runbook.md](docs/sprint5_runbook.md)`).
- Latency этапа rerank зафиксирована по `[TIMING]` из Sprint 4.1 (когда Sprint 4 будет сделан).

---

### Шаг 5.2: A/B тест весов `0.6/0.4` vs `0.7/0.3`

**Файлы:** `config/config.yaml`, `[scripts/patch_hybrid_weights.py](scripts/patch_hybrid_weights.py)`, `[scripts/sprint5_ab_compare.sh](scripts/sprint5_ab_compare.sh)`

Прогнать два варианта и сравнить строку `✅ Hit Rate:` в stdout (или сводку в `output/report_*.md`).
BM25 может давать больший вклад на коротких точных запросах.

**Текущее решение в репозитории до получения ваших замеров:** **vector=0.7 / keyword=0.3**
(консервативный baseline). После A/B оставьте в конфиге вариант с **большей Hit Rate**
при приемлемой Latency; если разница < 1 п.п. — разумно оставить **0.7/0.3**.

**Definition of Done:**

- Процедура и скрипты добавлены; замеры описаны в `[docs/sprint5_runbook.md](docs/sprint5_runbook.md)`.
- Оба варианта измерены на вашей машине; победитель записан в `[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)` и в `config/config.yaml`.

---

### Шаг 5.3: Miss Analysis — разбор промахов

**Источник:** последний `output/report_*.md` после gate (**не** `retriever.txt` — там нет Hit по эталону).

Черновик списка промахов:

```bash
python scripts/extract_miss_analysis.py
```

Для каждого Hit=0 ответьте на три вопроса (ручная часть):

1. Документ с ответом был проиндексирован? (`main.py retrieve -q "..."`)
2. Если да — rank в топе (6–10 / 11–20 / вне топ-20)?
3. Причина: Semantic Gap, Vocabulary Mismatch или Chunking?

Заполните таблицу в `[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)`.

**Зачем это нужно:** определяет приоритет Sprint 6–8.

**Definition of Done:**

- Скрипт извлечения промахов добавлен.
- Таблица заполнена для всех вопросов с Hit=0 (после gate).
- Указана главная причина промахов; при необходимости скорректирован порядок Sprint 6–8 в этом документе.

---

### Шаг 5.4: Evaluation Gate Sprint 5

```bash
docker compose exec rag-cli python main.py test --chunker=markdown \
  --retriever=hybrid --index-mode=test --force-index
```

Режим берётся из `evaluation_settings.mode` в конфиге (`all` — все вопросы и сценарии).

Заполните `[docs/sprint5_MEASUREMENTS.md](docs/sprint5_MEASUREMENTS.md)` и строку **Sprint 5** в §2.

**Definition of Done:**

- Hit Rate ≥ baseline 70% (ожидается рост за счёт `search_k=20`; при падении — Abort Criteria).
- Faithfulness / Relevance / Latency скопированы из отчёта.
- Miss Analysis (шаг 5.3) завершена по этому же прогону.

---

## Sprint 6: HyDE (Hypothetical Document Embeddings)

Строку **Sprint 6** в §2 заполняем после полного прогона **шага 6.6**.

**Цель:** Устранить Semantic Gap — вместо поиска по эмбеддингу вопроса
генерируется гипотетический ответ и ищется по его эмбеддингу.

**Предусловие:** Sprint 4 выполнен (Guard на history_aware_retriever).
Без этого HyDE добавит второй LLM-вызов перед поиском сверх незакрытого
паразитного reformulation-вызова.

**Реалистичная оценка прироста:** +10–15% Hit Rate (академические данные).
На нашем узком домене (ФПМИ) — возможно меньше, если промахи в основном
из-за Vocabulary Mismatch (выяснится в Sprint 5.3 Miss Analysis).

**Статус в репозитории (инженерная часть ✅):** реализовано в [`src/retrievers/hyde_retriever.py`](src/retrievers/hyde_retriever.py) (`HyDEQueryEmbeddings`, промпт HyDE, `ThreadPoolExecutor` + таймаут, fallback; при `num_hypotheses > 1` — усреднение эмбеддингов гипотез); обёртка подключена в [`chroma_bm25.py`](src/retrievers/chroma_bm25.py) и [`qdrant_retriever.py`](src/retrievers/qdrant_retriever.py); провайдер LLM для HyDE — [`di_containers.py`](src/di_containers.py). Переиндексация не нужна.

**Abort Criteria:**

- Если Hit Rate вырос менее чем на +3% **и** Latency выросла более чем на +3 s
  — по решению PO отключить (`hyde.enabled: false`), не включать в production.
- Если выбранная Ollama-модель недоступна или генерация одной гипотезы стабильно > 8 s
  на целевом железе — сменить модель (например тот же пулль, что и для ответов, или более лёгкий вариант) или уменьшить `num_hypotheses`/`timeout_seconds`; зафиксировать в конфиге.

**Документация:**

- [HyDE Paper (arxiv 2212.10496)](https://arxiv.org/abs/2212.10496)
- [LangChain HypotheticalDocumentEmbedder](https://python.langchain.com/api_reference/langchain/chains/langchain.chains.hyde.base.HypotheticalDocumentEmbedder.html)
- [LangChain: Custom Embeddings](https://python.langchain.com/docs/how_to/custom_embeddings/)
- [Ollama model library](https://ollama.com/library)

---

### Шаг 6.1: Конфиг — секция `hyde`

**Файл:** `config/config.yaml`

```yaml
hyde:
  enabled: false
  llm:
    type: "ollama"
    model: "llama3.1"   # желательно совпадает с providers.ollama.model — один образ/один pull
    temperature: 0.7
  timeout_seconds: 100        # см. также комментарии в config.yaml
  num_hypotheses: 1           # >1 улучшает качество при усреднении, но умножает latency
  verbose_console: false      # true или HYDE_CONSOLE=1 — строки INFO [HyDE] в консоли
```



**Definition of Done:**

- `hyde.enabled: false` (или `--hyde=off`) — поведение идентично базовым ретриверам без HyDE LLM для dense.
- `ollama pull` для модели из `hyde.llm.model` выполнен на целевом железе (совпадает с генерацией — один артефакт).
- Первая ручная генерация гипотезы (`ollama run <model>` с коротким промптом) укладывается в практический бюджет (ориентир 8 s для gate 6.6).

---

### Шаг 6.2: Промпт генерации гипотезы

**Файл:** `src/retrievers/hyde_retriever.py` (новый; начать с константы)

```python
HYDE_PROMPT = """Ты — справочная система ФПМИ БГУ. На основе вопроса ниже
напиши короткий фрагмент (2–3 предложения), который мог бы быть
ответом на этот вопрос на официальном сайте факультета.
Пиши официальным стилем. НЕ придумывай конкретных имён или дат.

Вопрос: {question}

Фрагмент:"""
```

**Документация:**

- [LangChain PromptTemplate](https://python.langchain.com/docs/concepts/prompt_templates/)

**Definition of Done:**

- Промпт содержит переменную `{question}`.
- Ручная проверка: вопрос «Кто декан ФПМИ?» → вывод содержит фразы
вида «Деканат факультета…», не конкретное имя.
- Вывод не длиннее 3–4 предложений при `num_hypotheses=1`.

---

### Шаг 6.3: `HyDEQueryEmbeddings`

**Файл:** `src/retrievers/hyde_retriever.py`

Обёртка над `Embeddings`:

- `embed_documents` — делегирует в базовые эмбеддинги без изменений.
- `embed_query` — генерирует гипотезу через LLM, эмбеддит её.
- При `asyncio.TimeoutError` или любой ошибке — fallback на базовый `embed_query`.

**Ключевая сложность:** `embed_query` вызывается **синхронно** из ChromaDB.
Если основной event loop уже запущен, нельзя использовать `asyncio.run()`.
Решение — `asyncio.to_thread` внутри синхронного wrapper или
`concurrent.futures.ThreadPoolExecutor`.

**Нюансы реализации:**
1. При использовании `ThreadPoolExecutor` для таймаута: помните, что поймав `TimeoutError`, мы отпускаем основной поток, но LLM в фоне продолжит генерировать гипотезу, потребляя CPU. Таймаут не должен быть слишком мал, чтобы не плодить "зависшие" фоновые запросы к Ollama.
2. При использовании E5-эмбеддингов (уже оборачиваемых в `E5QueryEmbeddings`), HyDE должен вызывать базовый `embed_query`, чтобы сгенерированная гипотеза автоматически получила нужный префикс `"query: "`.

**Документация:**

- [LangChain Embeddings interface](https://python.langchain.com/docs/concepts/embeddings/)
- [asyncio event loop nesting problem](https://docs.python.org/3/library/asyncio-eventloop.html)

**Definition of Done:**

- `embed_documents(["тест"])` не вызывает LLM.
- `embed_query("Кто декан?")` возвращает `List[float]`.
- При `timeout_seconds=0.001` метод возвращает базовый эмбеддинг, не
бросает исключение.
- Нет `RuntimeError: This event loop is already running` в async-контексте.
- При `num_hypotheses > 1` dense-эмбеддинг запроса — усреднение гипотез (см. реализацию), latency растёт пропорционально числу гипотез.

---

### Шаг 6.4: Интеграция в `create_chroma_bm25_retriever` и `create_qdrant_retriever`

**Файлы:** `src/retrievers/chroma_bm25.py`, `src/retrievers/qdrant_retriever.py`

В обе фабрики добавить параметр `hyde_llm: Optional[BaseLanguageModel] = None`.
При его наличии — оборачивать `embeddings_for_query` (dense-эмбеддинги) в `HyDEQueryEmbeddings`.

Sparse-поиск (BM25 в Chroma_bm25 и FastEmbedSparse в Qdrant) **не меняется**: он должен работать с оригинальным запросом. LangChain `QdrantVectorStore` при гибридном поиске корректно разделяет запрос: `embedding` получает гипотезу (через HyDE обертку), а `sparse_embedding` получает исходный текст.

**Документация:**

- [LangChain Chroma](https://python.langchain.com/docs/integrations/vectorstores/chroma/)
- [LangChain Qdrant](https://python.langchain.com/docs/integrations/vectorstores/qdrant/)

**Definition of Done:**

- `create_chroma_bm25_retriever(config, hyde_llm=None)` и `create_qdrant_retriever(config, hyde_llm=None)` → поведение Sprint 5.
- `create_chroma_bm25_retriever(config, hyde_llm=llm)` → Chroma использует
HyDE-эмбеддинги для запросов, документы индексируются как раньше.
- QdrantStore аналогично корректно использует HyDE только для `embedding`, оставляя `sparse_embedding` как есть.
- Переиндексация при включении HyDE **не требуется**.

---

### Шаг 6.5: DI-контейнер

**Файл:** `src/di_containers.py`

Провайдер возвращает LLM только при `hyde.enabled: true`, иначе `None`.

Реализация: [`src/di_containers.py`](src/di_containers.py) — `hyde_llm =
providers.Callable(_hyde_llm_from_config, hyde_cfg=config.hyde)`; при
`hyde.enabled: false` возвращается `None`, ретриверы получают базовые dense-эмбеддинги.

**Документация:**

- [dependency-injector Callable provider](https://python-dependency-injector.ets-labs.org/providers/callable.html)

**Definition of Done:**

- При `hyde.enabled: false` — контейнер не инициализирует LLM для
retrieval (проверить: нет логов «Инициализация...» для Hyde LLM).
- `container.rag_chain()` создаётся без ошибок в обоих режимах.

---

### Шаг 6.6: Evaluation Gate Sprint 6

```bash
# Включить HyDE: либо hyde.enabled: true в config, либо без правки конфига:
docker compose exec rag-cli python main.py test --chunker=markdown \
  --retriever=hybrid --hyde=on --index-mode=test
```

При сравнении A/B имеет смысл зафиксировать один способ включения (`yaml` vs `--hyde`) на весь прогон.

Измерить время первого и последующих запросов отдельно (HyDE влияет на каждый запрос).

Заполнить строку **Sprint 6** в §2.

**Definition of Done:**

- Hit Rate > Sprint 5 (ожидаемо: +5–15%).
- Latency зафиксирована. Если > 15s — активировать Abort Criteria.
- Таймаут HyDE срабатывал в < 20% запросов (проверить по логам
`HyDE fallback to base embedding`).
- В соответствующих прогонах eval в `output/trace_*.md` присутствует блок ### HyDE
(ретриева́льный контекст; Telegram-путь трассировки HyDE может не включать его).

---

### Шаг 6.7: Наблюдаемость и матрица A/B HyDE

- **Конфиг матрицы:** в `evaluation_settings.scenarios` добавлены `chroma_bm25_hyde` и `qdrant_hyde` (dense через HyDE, sparse без изменений) — см. [`config/config.yaml`](config/config.yaml).
- **CLI:** `python main.py test | answer | retrieve --hyde=on|off` переопределяет `hyde.enabled` только на время команды (`main.py`).
- **`test.sh`:** переменные `RAG_HYDE`, интерактивный пункт HyDE для быстрых прогонов.
- **Trace:** блок `### HyDE` в `output/trace_*.md` + опционально `hyde.verbose_console` / `HYDE_CONSOLE=1` для строк в stdout.

---

## Sprint 7: Small-to-Big Retrieval (Parent Document Retrieval)

**Цель:** Малые чанки для поиска, родительские секции для контекста LLM.

**Предусловие:** Miss Analysis (Sprint 5.3). Если основная причина промахов —
не Chunking, а Vocabulary Mismatch — рассмотреть смену очерёдности Sprint 7 и 8.

**Реалистичная оценка:** Прирост Hit Rate зависит от доли вопросов где
контекст фрагмента критически важен. На FAQ-данных ФПМИ (деканат, расписание,
проходные баллы) — ожидаемо +5–12%.

**Abort Criteria:**

- Если индексация с parent-child на полном сайте занимает > 30 минут —
оптимизировать батчинг или отложить.
- Если `parent_docstore.pkl` > 500MB при полной индексации — перейти на
SQLite-хранилище вместо pickle.

**Документация:**

- [LangChain ParentDocumentRetriever](https://python.langchain.com/docs/how_to/parent_document_retriever/)
- [LangChain InMemoryStore](https://python.langchain.com/api_reference/core/stores/langchain_core.stores.InMemoryStore.html)
- [LangChain RecursiveCharacterTextSplitter](https://python.langchain.com/docs/how_to/recursive_text_splitter/)
- [Python pickle](https://docs.python.org/3/library/pickle.html)

---

### Шаг 7.1: Конфиг — секция `parent_document`

**Файл:** `config/config.yaml`

```yaml
parent_document:
  enabled: false
  child_chunk_size: 300
  parent_chunk_size: 1200
  docstore_path: "data/parent_docstore.pkl"
```

**Definition of Done:**

- При `enabled: false` — нет изменений в поведении.

---

### Шаг 7.2: `ParentChildHTMLChunker`

**Файл:** `src/parsing_and_chunking/chunkers/parent_child_chunker.py`

Два уровня: parent (`SemanticHTMLChunker` секции с `doc_id` в metadata),
children (разбивка каждого parent через `RecursiveCharacterTextSplitter` с `parent_id`).

Интерфейс:

```python
def chunk(self, document: Document) -> List[Document]:
    """Только children — для совместимости с ChunkerInterface."""

def chunk_with_parents(
    self, document: Document
) -> tuple[List[Document], List[Document]]:
    """Возвращает (children, parents)."""
```

**Definition of Done:**

- `child.metadata['parent_id']` == `parent.metadata['doc_id']` для
каждой пары.
- `len(children) > len(parents)` — в среднем 3–5 детей на родителя.
- `chunk(doc)` возвращает только children (интерфейс не сломан).

---

### Шаг 7.3: Индексационный пайплайн

**Файл:** `src/pipelines/indexing/pipeline.py`

При `parent_document.enabled: true`:

- В ChromaDB/BM25 идут только **children** (для поиска).
- parent map (`{doc_id: Document}`) сохраняется в `docstore_path` через pickle.

**Definition of Done:**

- После индексации `parent_docstore.pkl` существует.
- `len(pickle.load(...))` == количество уникальных parent-чанков.
- Обычная индексация (`enabled: false`) не затронута.

---

### Шаг 7.4: `ParentDocumentRetriever`

**Файл:** `src/retrievers/parent_document_retriever.py`

Обёртка над `BaseRetriever`: поиск через base_retriever (child-кандидаты),
замена каждого child на parent из docstore, дедупликация по `parent_id`,
fallback на child при отсутствии в docstore.

**Документация:**

- [LangChain BaseRetriever](https://python.langchain.com/docs/how_to/custom_retriever/)

**Definition of Done:**

- Дедупликация: если 3 ребёнка указывают на один parent — вернуть его
один раз, не три.
- Fallback: отсутствующий `parent_id` → возвращается child, не исключение.
- Размер `docstore` в памяти зафиксирован при тест-индексации.

---

### Шаг 7.5: DI и CLI

**Файлы:** `src/di_containers.py`, при необходимости `main.py`

Добавить `--chunker=parent` в CLI choices. Опционально оборачивать
`final_retriever` в `ParentDocumentRetriever` при `parent_document.enabled: true`.

**Definition of Done:**

- `parent_document.enabled: false` — без регрессии Sprint 6.
- `python main.py index test --chunker=parent` проходит без ошибок.

---

### Шаг 7.6: Evaluation Gate Sprint 7

```bash
docker-compose exec rag-cli python main.py test --chunker=parent --force-index
```

Заполнить строку **Sprint 7** в §2. Отдельно зафиксировать размер
`parent_docstore.pkl` в МБ.

**Definition of Done:**

- Hit Rate не ниже Sprint 6.
- LLM получает полные секции, не изолированные строки таблиц
(проверить по `output/retriever.txt`).

---

## Sprint 8: Query Normalization + Miss-Driven Vocabulary

**Цель:** Убрать Vocabulary Mismatch — rule-based препроцессинг без LLM.

**Принципиальное отличие от предыдущих спринтов:** Словарь пополняется
**итерационно** на основе Miss Analysis (Sprint 5.3). Нельзя угадать синонимы
заранее — только анализировать реальные промахи. Этот спринт живёт дольше
остальных.

**Abort Criteria:** Не применяется — нет LLM, нет риска ухудшения Latency.
Если нормализация ухудшает Hit Rate (редкий кейс: overstemming) —
отключить через флаги `expand_synonyms: false` / `expand_abbreviations: false`.

**Документация:**

- [Python re — регулярные выражения](https://docs.python.org/3/library/re.html)
- [LangChain custom retriever](https://python.langchain.com/docs/how_to/custom_retriever/)
- [NLTK Snowball](https://www.nltk.org/api/nltk.stem.snowball.html)
- [pytest](https://docs.pytest.org/en/stable/)

---

### Шаг 8.1: Конфиг — секция `query_normalization`

**Файл:** `config/config.yaml`

```yaml
query_normalization:
  enabled: true
  expand_abbreviations: true   # ФПМИ → Факультет прикладной математики...
  normalize_numbers: true      # три → 3, второй → 2
  expand_synonyms: true        # вступительные баллы → проходной балл
```

**Definition of Done:**

- `enabled: false` — поведение без нормализации.
- Гранулярные флаги работают независимо (можно включить только числа).

---

### Шаг 8.2: Словарь ФПМИ

**Файл:** `src/util/fpmi_vocabulary.py`

```python
# Пополнять по таблице Miss Analysis из Sprint 5.3

ABBREVIATIONS: dict[str, str] = {
    "фпми": "факультет прикладной математики и информатики",
    "фпмии": "факультет прикладной математики и информатики",
    "бгу": "белорусский государственный университет",
    "цт": "централизованное тестирование",
    "рт": "репетиционное тестирование",
}

SYNONYMS: dict[str, str] = {
    "вступительные баллы": "проходной балл",
    "вступительные испытания": "вступительные экзамены",
    "деканша": "декан",
    "завкафедрой": "заведующий кафедрой",
}

WORD_NUMBERS: dict[str, str] = {
    "один": "1", "первый": "1", "первого": "1",
    "два": "2", "второй": "2", "второго": "2",
    "три": "3", "третий": "3",
    "четыре": "4", "четвёртый": "4",
    "пять": "5", "пятый": "5",
}
```

**Definition of Done:**

- Минимум 5 записей в каждом словаре.
- Словарь заполнен данными из Miss Analysis, а не угадан.

---

### Шаг 8.3: `QueryNormalizer`

**Файл:** `src/util/query_normalizer.py`

Порядок операций: числа → аббревиатуры → синонимы (порядок важен: нормализовать
числа перед поиском аббревиатур).

**Definition of Done:**

- `normalize("ФПМИ декан")` содержит «факультет прикладной математики».
- `normalize("вступительные баллы второй курс")` содержит «проходной балл»
и «2».
- Пустая строка и английский текст возвращаются без исключений.

---

### Шаг 8.4: `QueryNormalizingRetriever`

**Файл:** `src/retrievers/normalizing_retriever.py`

Обёртка над `BaseRetriever`: вызвать `normalizer.normalize(query)` перед
`base_retriever.invoke(...)`.

**Definition of Done:**

- Возвращаемые документы не фильтруются — меняется только строка запроса.

---

### Шаг 8.5: DI

**Файл:** `src/di_containers.py`

Подключить при `query_normalization.enabled: true` поверх цепочки Sprint 7.

**Definition of Done:**

- Цепочка обёрток: `NormalizingRetriever → ParentDocumentRetriever → AsyncEnsembleRetriever → [Chroma (HyDE) + BM25]`.
- Каждый слой отключается через конфиг независимо.

---

### Шаг 8.6: Юнит-тесты нормализатора

**Файл:** `tests/test_query_normalizer.py`

```python
from src.util.query_normalizer import QueryNormalizer
n = QueryNormalizer()

assert "факультет прикладной математики" in n.normalize("ФПМИ")
assert "2" in n.normalize("второй курс")
assert "проходной балл" in n.normalize("вступительные баллы")
# Нейтральный запрос — не падает
assert n.normalize("когда начинается сессия?")
```

**Definition of Done:**

- Все тест-кейсы проходят.
- Время выполнения `normalize()` < 1ms (rule-based, не ML).

---

### Шаг 8.7: Evaluation Gate Sprint 8 + Финальная таблица

```bash
docker-compose exec rag-cli python main.py test --chunker=parent \
  --retriever=hybrid --index-mode=test
```

Заполнить строку **Sprint 8** и финальную строку **5+6+7+8** в §2.

**Definition of Done:**

- Hit Rate ≥ 88% (цель) при Latency ≤ 12s (цель) — или задокументировано
отклонение с обоснованием.
- Словарь обновлён минимум одним новым синонимом по результатам теста.

---

## 3. Зависимости между спринтами

```
Sprint 2 (Evaluation) ──────┐
                             ├──► Sprint 4 (Latency) ──► Sprint 5 (Quick Wins)
Sprint 3 (Memory) ──────────┘                        └──► (Miss Analysis) ──► Sprint 6/7/8
```

**Жёсткие зависимости:**

- Sprint 4 → Sprint 5 → Sprint 6 (Guard на history_aware обязателен до HyDE)
- Sprint 5.3 Miss Analysis → определяет порядок Sprint 6, 7, 8

**Мягкие зависимости:**

- Sprint 6, 7, 8 логически независимы; каждый управляется флагом конфига
- Порядок по **ожидаемому ROI** (скорректировать по Miss Analysis):
Sprint 4 → Sprint 5 → Sprint 8 → Sprint 6 → Sprint 7

**Рекомендуемый порядок по соотношению риск/выгода:**


| Sprint          | Риск Latency      | Риск регрессии HR | Ожидаемый прирост HR |
| --------------- | ----------------- | ----------------- | -------------------- |
| 4 Latency       | снижение          | нет               | −5s                  |
| 5 Quick Wins    | умеренный (+1–3s) | низкий            | +5–8%                |
| 8 Normalization | нет               | нет               | +5–10%               |
| 6 HyDE          | умеренный (+2–4s) | нет               | +10–15%              |
| 7 Parent Doc    | низкий            | нет               | +5–12%               |


