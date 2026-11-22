#!/bin/bash
# Нагрузочный тест одной командой (ADR-014): поднять стек ragload, перезапустить бота (пустые кэши), прогнать сценарий Gatling,
# сложить отчёт Gatling рядом со сводкой.
#
#   bash scripts/run-load.sh <сценарий> [--vps] [--keep-cache] [--stub-limits <RPM> <TPM>] [--real-llm] [-Pload.<ключ>=<значение> …]
#
#   сценарий       stairs | constant | stress | spike | repeats | dialogs (параметры — load-test.yaml)
#   --vps          бот ограничен как VPS: 4 ядра, 8 ГБ (compose/vps-override.yml)
#   --keep-cache   не перезапускать бота перед прогоном (кэш поиска остаётся от прошлого прогона)
#   --search-cache включить кэш поиска (500 записей, как в работе); по умолчанию выключен — меряется ёмкость, а не кэш
#   --stub-limits  включить в заглушке лимиты провайдера: запросов и токенов в минуту на модель
#   --overlay <f>  дополнительное наложение compose (настройки бота для замера улучшения), например compose/tuning/cpu-threads-6.yml
#   --label <имя>  подпись прогона: попадает в имя папки и в сводку («cpu-threads-6»)
#   --allow-battery запуск от батареи; по умолчанию запрещён: macOS снижает частоту процессора, замеры несравнимы
#   --real-llm     режим B: настоящий Qwen вместо заглушки. СТОИТ ДЕНЕГ. Только по согласию автора, с ценой заранее
#   -Pload.…       переопределить значение load-test.yaml, например -Pload.scenarios.repeats.repeat-share=0.5
#
# Результат: faculty-tg-bot-kt/out/load/<время>-<сценарий>/ — summary.md, charts.html, requests.csv, samples.csv, gatling/.
set -u
source "$(dirname "${BASH_SOURCE[0]}")/load-env.sh" || exit 1
cd "${LOAD_ROOT}" || exit 1

SCENARIO="${1:?Укажите сценарий: stairs | constant | stress | spike | repeats | dialogs}"; shift
case "${SCENARIO}" in
  stairs) SIM=StairsSimulation ;; constant) SIM=ConstantRateSimulation ;; stress) SIM=StressSimulation ;;
  spike) SIM=SpikeSimulation ;; repeats) SIM=RepeatsSimulation ;; dialogs) SIM=DialogSimulation ;;
  *) echo "Неизвестный сценарий: ${SCENARIO}"; exit 1 ;;
esac

export LOAD_SEARCH_CACHE_ENTRIES=0
HARDWARE="mac"; KEEP_CACHE=0; LLM_MODE="stub"; GRADLE_ARGS=()
EXTRA_COMPOSE_FILES=()
export STUB_LIMITS_ENABLED=false
export LOAD_RUN_LABEL="" LOAD_STACK_OVERLAYS="—"; ALLOW_BATTERY=0
while [ $# -gt 0 ]; do
  case "$1" in
    --vps) EXTRA_COMPOSE_FILES+=(-f "${LOAD_ROOT}/compose/vps-override.yml"); HARDWARE="vps-4cpu-8g" ;;
    --keep-cache) KEEP_CACHE=1 ;;
    --search-cache) export LOAD_SEARCH_CACHE_ENTRIES=500 ;;
    --overlay) EXTRA_COMPOSE_FILES+=(-f "${LOAD_ROOT}/$2"); [ "${LOAD_STACK_OVERLAYS}" = "—" ] && LOAD_STACK_OVERLAYS="$2" || LOAD_STACK_OVERLAYS="${LOAD_STACK_OVERLAYS}, $2"; shift ;;
    --label) export LOAD_RUN_LABEL="$2"; shift ;;
    --allow-battery) ALLOW_BATTERY=1 ;;
    --stub-limits) export STUB_LIMITS_ENABLED=true STUB_LIMITS_REQUESTS_PER_MINUTE="$2" STUB_LIMITS_TOKENS_PER_MINUTE="$3"; shift 2 ;;
    --real-llm)
      LLM_MODE="qwen"
      LOAD_QWEN_BASE_URL="$(env_value QWEN_BASE_URL)"; export LOAD_QWEN_BASE_URL="${LOAD_QWEN_BASE_URL:-https://dashscope-intl.aliyuncs.com/compatible-mode/v1}"
      LOAD_QWEN_API_KEY="$(env_value QWEN_API_KEY)"; export LOAD_QWEN_API_KEY="${LOAD_QWEN_API_KEY:?Для --real-llm нужен QWEN_API_KEY в rag/.env}" ;;
    -P*) GRADLE_ARGS+=("$1") ;;
    *) echo "Неизвестный параметр: $1"; exit 1 ;;
  esac
  shift
done

# По умолчанию оба вызова Qwen идут в заглушку. Пользовательские наложения применяются последними.
if [ "${LLM_MODE}" = "stub" ]; then
  COMPOSE_FILES+=(-f "${LOAD_ROOT}/compose/external-reranker.yml")
fi
COMPOSE_FILES+=(${EXTRA_COMPOSE_FILES[@]+"${EXTRA_COMPOSE_FILES[@]}"})

log() { echo "[$(date +%H:%M:%S)] $*"; }

# Питание: от батареи macOS снижает частоту процессора, и замеры разных прогонов перестают быть сравнимыми.
if [ "${ALLOW_BATTERY}" -eq 0 ] && pmset -g batt 2>/dev/null | head -1 | grep -q "Battery Power"; then
  echo "Mac работает от батареи. Подключите зарядку или запустите с --allow-battery (замер будет несравним)."; exit 1
fi

# 1. Заглушка модели: архив собирается на хосте, образ его только запускает.
log "сборка заглушки модели"
./gradlew -q :llm-stub:bootJar || exit 1

# 2. Индекс: копия тома Qdrant стека прогонов качества (один раз). Своя база Postgres создаётся пустой.
if ! docker volume inspect "${P}_qdrant-data" >/dev/null 2>&1; then
  docker volume inspect ragtest6_qdrant-data >/dev/null 2>&1 || { echo "Нет тома ragtest6_qdrant-data с индексом"; exit 1; }
  log "копирую индекс Qdrant из ragtest6 в ${P}"
  docker volume create "${P}_qdrant-data" >/dev/null
  docker run --rm -v ragtest6_qdrant-data:/from:ro -v "${P}_qdrant-data":/to alpine sh -c 'cp -a /from/. /to/' || exit 1
fi

# 3. Стек: сборка бота из рабочей копии rag/, запуск, перезапуск бота для пустых кэшей.
log "запуск стека ${P}: железо ${HARDWARE}, модель ${LLM_MODE}, лимиты заглушки ${STUB_LIMITS_ENABLED}, кэш поиска ${LOAD_SEARCH_CACHE_ENTRIES}"
docker compose -p "${P}" "${COMPOSE_FILES[@]}" up -d --build || exit 1
if [ "${KEEP_CACHE}" -eq 0 ]; then
  log "перезапуск бота: кэш поиска пуст"
  docker compose -p "${P}" "${COMPOSE_FILES[@]}" restart bot >/dev/null || exit 1
fi
n=0
until curl -fs "localhost:${BOT_PORT}/actuator/health/readiness" >/dev/null 2>&1; do
  sleep 5; n=$((n+5))
  [ $((n % 30)) -eq 0 ] && log "жду готовности бота, ${n} с из 600"
  [ ${n} -ge 600 ] && { echo "Бот не готов за 600 с"; docker logs --tail 30 "${P}-bot-1" 2>&1 | grep -v "^WARNING"; exit 1; }
done
log "бот готов: $(docker logs "${P}-bot-1" 2>&1 | grep -o 'База знаний готова: [0-9]* фрагментов' | tail -1)"

# 4. Прогон Gatling. Описание стека попадает в сводку.
export LOAD_STACK_HARDWARE="${HARDWARE}" LOAD_STACK_LLM="${LLM_MODE}" LOAD_STACK_STUB_LIMITS="${STUB_LIMITS_ENABLED}"
export LOAD_STACK_SEARCH_CACHE="${LOAD_SEARCH_CACHE_ENTRIES}" LOAD_STACK_OVERLAYS
export LOAD_STACK_POWER; LOAD_STACK_POWER="$(pmset -g batt 2>/dev/null | head -1 | grep -o "'.*'" | tr -d "'")"
export LOAD_STACK_RAG_REV; LOAD_STACK_RAG_REV="$(git -C "${RAG_ROOT}" rev-parse --short HEAD)$(git -C "${RAG_ROOT}" diff --quiet -- . || echo '+правки')"
rm -f build/last-run.txt
log "прогон ${SIM}"
./gradlew gatlingRun --simulation "shuman.bsu.famcs.loadtest.simulation.${SIM}" --non-interactive \
  "-Pload.target.base-url=http://localhost:${BOT_PORT}" "-Pload.sampling.stub-metrics-url=http://localhost:${STUB_PORT}/actuator/prometheus" \
  "-Pload.sampling.bot-metrics-url=http://localhost:${BOT_PORT}/actuator/prometheus" ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}
STATUS=$?

# 5. Отчёт Gatling — в папку прогона.
if [ -s build/last-run.txt ]; then
  RUN_DIR="$(cat build/last-run.txt)"
  REPORT="$(ls -dt build/reports/gatling/*/ 2>/dev/null | head -1)"
  [ -n "${REPORT}" ] && cp -R "${REPORT}" "${RUN_DIR}/gatling"
  log "готово: ${RUN_DIR}/summary.md, графики ${RUN_DIR}/charts.html, отчёт Gatling ${RUN_DIR}/gatling/index.html"
fi
exit ${STATUS}
