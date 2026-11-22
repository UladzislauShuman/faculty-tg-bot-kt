# Нагрузочный тест бота

Сколько пользователей выдерживает бот, где узкое место, что его расширяет. Решение и варианты — ADR-014 (`docs/Архитектура/Решения ADR/`).

| Что | Где |
|---|---|
| Инструмент | Gatling 3.16, сценарии на Kotlin (`src/gatling/kotlin`) |
| Логика без Gatling | `src/main/kotlin`: вопросы, запись запросов, сбор метрик, сводка и графики; тесты в `src/test` |
| Заглушка модели | `llm-stub/`: OpenAI-совместимый `/v1/chat/completions`, задержка и лимиты провайдера из конфига |
| Параметры | `load-test.yaml` (подписаны); заглушка — `llm-stub/src/main/resources/application.yaml` |
| Стек | Проект compose `ragload`: бот из рабочей копии `rag/`, свой Postgres, копия индекса Qdrant из `ragtest6`, заглушка |
| Результаты | `../out/load/<время>-<сценарий>/` (не в git) |

## Запуск одной командой

```bash
bash scripts/run-load.sh stairs
```

Скрипт собирает заглушку, поднимает стек `ragload` (бот на `localhost:8081`), перезапускает бота (пустой кэш поиска), разогревает его тремя вопросами, гоняет сценарий и кладёт отчёт Gatling рядом со сводкой. Прогресс печатается раз в 30 с: «N мин из M, осталось ≈ …».

| Сценарий | Нагрузка (по умолчанию) | Вопрос |
|---|---|---|
| `stairs` | 1 → 2 → 4 → 8 → 10 → 16 → 20 одновременных пользователей по 3 мин | где ломается p95 и начинаются отказы |
| `constant` | 1 вопрос/с × 10 мин | цель M-3 |
| `stress` | 3 вопроса/с × 3 мин, затем 0,1/с × 3 мин | отказы и восстановление |
| `spike` | 20 вопросов разом, затем 0,1/с × 3 мин | как очередь гасит пик |
| `repeats` | 0,3/с × 5 мин, доля повторов из `repeat-share` | эффект кэша поиска |
| `dialogs` | 4 диалога одновременно по 3–5 шагов, 5 мин | нагрузка переписчика и истории |

| Флаг | Что делает |
|---|---|
| `--vps` | бот ограничен как будущий сервер: 4 ядра, 8 ГБ (`compose/vps-override.yml`) |
| `--keep-cache` | не перезапускать бота перед прогоном |
| `--stub-limits <RPM> <TPM>` | заглушка отвечает 429, как Alibaba, сверх лимита на модель |
| `--real-llm` | режим B: настоящий Qwen. **Стоит денег**, только по согласию автора и с ценой заранее |
| `-Pload.<ключ>=<значение>` | переопределить `load-test.yaml`: `-Pload.scenarios.repeats.repeat-share=0.5`, `-Pload.scenarios.stairs.levels=1,2,4` |

Примеры:

```bash
bash scripts/run-load.sh stairs --vps
```

```bash
bash scripts/run-load.sh repeats -Pload.scenarios.repeats.repeat-share=0.5
```

```bash
bash scripts/run-load.sh constant --stub-limits 30 5000000
```

Остановить стек (тома остаются):

```bash
bash scripts/load-stack-down.sh
```

## Сравнение VPS и внешнего реранкера

Нагрузочный стек по умолчанию посылает реальные HTTP-запросы клиента Qwen к заглушке DashScope. Она возвращает оценки после 300 мс (настройка stub.rerank-delay) и сохраняет исходный порядок результатов. Генерация тоже идёт через заглушку. Это замер серверной нагрузки без расхода токенов и оценки качества ранжирования. Проверьте наличие rerank_calls_total с outcome=success в samples.csv.

```bash
bash scripts/run-load.sh stairs --overlay compose/vps-2x4.yml --label http-2x4 -Pload.scenarios.stairs.levels=1,4,8 -Pload.scenarios.stairs.level-duration=40s
bash scripts/run-load.sh stairs --overlay compose/vps-4x8.yml --label http-4x8 -Pload.scenarios.stairs.levels=1,4,8 -Pload.scenarios.stairs.level-duration=40s
bash scripts/run-load.sh constant --overlay compose/vps-4x8.yml --label http-4x8-10rps-baseline -Pload.scenarios.constant.rate=10 -Pload.scenarios.constant.duration=2m
bash scripts/run-load.sh constant --overlay compose/vps-4x8.yml --overlay compose/tuning/storage-batch.yml --label http-4x8-10rps-batch -Pload.scenarios.constant.rate=10 -Pload.scenarios.constant.duration=2m
```

Первая команда использует `bot.storage-batch.enabled: false` из `rag/src/main/resources/application.yaml`. Во второй переключатель включает пакетный гибридный поиск Qdrant и пакетную запись журнала ответов в PostgreSQL. В `samples.csv` сравните `bot_storage_batch_size_sum` и `bot_storage_batch_size_count` с меткой `backend`. Их отношение показывает средний размер отправленного пакета.

Бюджет распределён между ботом, PostgreSQL и Qdrant. Генератор нагрузки, заглушка и ОС находятся вне бюджета. На 2/4 куча JVM ограничена 768 МиБ, чтобы оставить память локальному bge-m3. Индекс уже готов. Для оценки VPS с учётом ОС и первой индексации повторите замер в отдельной Linux-ВМ.

Ступени измеряют завершённые ответы в секунду при заданном числе одновременных клиентов. В итоговой сводке пропускная способность выражена в ответах в минуту, включая NO_INFO. Проверяйте статусы отдельно. Чтобы проверить стабильность при входящем потоке 1 запрос/с, используйте сценарий constant и смотрите очередь, долю отказов и p95.

### Если сборка образа висит на «load metadata for docker.io/…»

Причина (замерено 2026-11-11): помощник учётных данных `docker-credential-desktop get` не отвечает (ждёт связку ключей macOS). Docker Hub при этом доступен. Обход без изменения настроек Docker: папка настроек без `credsStore`. Публичные образы скачиваются анонимно.

```bash
mkdir -p /tmp/docker-anon && ln -sfn ~/.docker/cli-plugins /tmp/docker-anon/cli-plugins && ln -sfn ~/.docker/contexts /tmp/docker-anon/contexts && echo '{"currentContext":"desktop-linux"}' > /tmp/docker-anon/config.json
```

```bash
DOCKER_CONFIG=/tmp/docker-anon bash scripts/run-load.sh stairs
```

## Как читать результат

| Файл | Что внутри |
|---|---|
| `summary.md` | условия; по отрезкам: отправлено, ответов в минуту, p50/p95/p99, доли статусов, ожидание в очереди; этапы (поиск, реранкер, генерация); CPU и память бота; вызовы модели в минуту |
| `charts.html` | задержка и пропускная способность по отрезкам (точка насыщения), доля «перегрузки», каждый вопрос во времени, очередь, CPU |
| `gatling/index.html` | отчёт Gatling: перцентили во времени, активные пользователи. KO — бот не дал ответа по существу (OVERLOADED, ERROR) |
| `requests.csv` | каждый запрос: время, статус, задержка, этапы из трассы |
| `samples.csv` | метрики бота, заглушки и `docker stats` раз в 5 с |
| `phases.csv` | таблица отрезков для сравнения прогонов |

Правила чтения:
- Время ответа считается по ответам ANSWERED и NO_INFO. Отказы считаются отдельно — долей.
- Пропускная способность — ответы, пришедшие за отрезок, в минуту. Задержка — по вопросам, отправленным в отрезке.
- CPU в процентах одного ядра: 400% — 4 ядра заняты полностью.
- Заглушка не воспроизводит качество ответа. Режим A меряет ёмкость бота, а не качество.
- Нагрузка идёт через HTTP-вход. Адаптер Telegram в замер не входит.

## Сравнение прогонов на одном графике

```bash
./gradlew compareRuns -Pcompare="../out/load/compare.html;Mac=../out/load/<папка прогона 1>;VPS=../out/load/<папка прогона 2>"
```

До четырёх прогонов: p95 и пропускная способность от нагрузки, цель p95 — пунктир. Улучшения гоняются флагами `--overlay compose/tuning/<файл>.yml --label <имя>`.

## С чего читать код

1. `src/gatling/kotlin/.../simulation/StairsSimulation.kt` — сценарий целиком на одном экране.
2. `src/gatling/kotlin/.../request/AskChain.kt` — один вопрос: запрос, проверки, запись итога.
3. `src/main/kotlin/.../run/service/LoadRun.kt` — прогон: разогрев → метрики → нагрузка → сводка.
4. `src/main/kotlin/.../report/service/PhaseStatsCalculator.kt` — как считаются числа сводки.
5. `llm-stub/src/main/kotlin/.../completion/service/CompletionService.kt` — что делает заглушка с вызовом модели.

## Проверка модуля

```bash
./gradlew build
```

Сборка, ktlint и юнит-тесты модуля и заглушки. Прогоны нагрузки в сборку не входят.
