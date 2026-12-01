#!/bin/bash
# Сквозной прогон качества целиком на Qwen: сбор ответов ботом и судья в облаке. Локальных LLM нет; на ноутбуке работают
# только Docker (Postgres, Qdrant) и поиск бота (эмбеддинги и реранкер ONNX). Индекс берётся существующий (стек ragtest6).
#   bash scripts/eval-e2e-qwen.sh <метка> [--retrieval]
# <метка> — имя папки результата: out/qa_run_<дата>_<метка>. --retrieval — сначала замер поиска по вариантам (без LLM, ≈ 40 мин CPU).
# Модели: QWEN_MODEL_EVAL (ответ), QWEN_FAST_MODEL_EVAL (классификатор, переписывание), QWEN_JUDGE_MODEL_EVAL (судья);
# по умолчанию qwen3.8-flash, qwen3.7-flash, qwen3.7-max. Резерв цепочки выключен: весь прогон идёт на этих моделях; если у модели кончится
# пакет, сбор остановится после 10 отказов подряд (eval.maxFailuresInRow), а не накопит сотни «перегрузок».
# Журнал с отметками времени: out/qa_run_<дата>_<метка>/run.log.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}"
LABEL="${1:?Укажите метку прогона, например: bash scripts/eval-e2e-qwen.sh qwen_temporal_glossary}"
OUT="../out/qa_run_$(date +%Y-%m-%d)_${LABEL}"
P=ragtest6
mkdir -p "${OUT}"
LOG="${OUT}/run.log"
log() { echo "[$(date +%H:%M:%S)] $*" | tee -a "${LOG}"; }

set -a; source ./.env; set +a
# Секреты стека: из уже созданных контейнеров (том Postgres создан с их паролем), иначе из .env (уже загружен выше).
secret() { docker inspect "$1" --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null | grep "^$2=" | head -1 | cut -d= -f2-; }
from_container="$(secret ${P}-postgres-1 POSTGRES_PASSWORD)"; POSTGRES_PASSWORD="${from_container:-${POSTGRES_PASSWORD:-}}"
from_container="$(secret ${P}-bot-1 BOT_HASH_SECRET)"; BOT_HASH_SECRET="${from_container:-${BOT_HASH_SECRET:-}}"
from_container="$(secret ${P}-bot-1 BOT_HTTP_API_KEY)"; BOT_HTTP_API_KEY="${from_container:-${BOT_HTTP_API_KEY:-}}"
export POSTGRES_PASSWORD BOT_HASH_SECRET BOT_HTTP_API_KEY EVAL_API_KEY="${BOT_HTTP_API_KEY}"
# FALLBACK_EVAL=true — разрешить резерв цепочки: нужно, когда пакета одной модели (1 млн токенов) не хватает на весь прогон
# (≈ 1,3 млн на 223 вопроса при 10 разделах). Какая модель ответила, видно в e2e_answers.jsonl (поле model).
export BOT_PROFILES=docker,qwen BOT_HTTP_ENABLED=true BOT_TELEGRAM_ENABLED=false BOT_LLM_RESILIENCE_FALLBACK_ENABLED="${FALLBACK_EVAL:-false}"
# Свои имена переменных: файл настроек задаёт QWEN_MODEL и QWEN_JUDGE_MODEL для бота, там может стоять модель с выбранным пакетом.
export QWEN_MODEL="${QWEN_MODEL_EVAL:-qwen3.8-flash}" QWEN_FAST_MODEL="${QWEN_FAST_MODEL_EVAL:-qwen3.7-flash}" QWEN_JUDGE_MODEL="${QWEN_JUDGE_MODEL_EVAL:-qwen3.7-max}"
COMPOSE=(docker compose -p "${P}" -f docker-compose.yml -f scripts/eval-override.yml)

log "=== прогон ${LABEL}: ответ ${QWEN_MODEL}, классификатор ${QWEN_FAST_MODEL}, судья ${QWEN_JUDGE_MODEL} ==="
log "проверка моделей"
PROBE="$(bash scripts/probe-models.sh "${QWEN_MODEL}" "${QWEN_FAST_MODEL}" "${QWEN_JUDGE_MODEL}")"
echo "${PROBE}" | tee -a "${LOG}"
if echo "${PROBE}" | tail -n +2 | grep -qv "живая"; then
  log "СТОП: одна из моделей не отвечает (см. таблицу выше). Задайте другую: QWEN_MODEL_EVAL, QWEN_FAST_MODEL_EVAL, QWEN_JUDGE_MODEL_EVAL"
  exit 1
fi

log "сборка и запуск стека ${P} (Telegram выключен)"
"${COMPOSE[@]}" up -d --build >> "${LOG}" 2>&1
n=0
until curl -fs localhost:8080/actuator/health/readiness >/dev/null 2>&1; do
  sleep 5; n=$((n+5))
  [ $((n % 60)) -eq 0 ] && log "жду готовности бота, ${n} с"
  [ ${n} -ge 600 ] && { log "СТОП: бот не готов за 600 с"; exit 1; }
done
log "бот готов: $(docker logs ${P}-bot-1 2>&1 | grep -o 'База знаний готова: [0-9]* фрагментов' | tail -1)"

if [ "${2:-}" = "--retrieval" ]; then
  log "замер поиска по вариантам (без LLM)"
  ./gradlew evalTest --tests '*RankingVariantsEvalTest' 2>&1 | grep -E "Вариант|Варианты|\|" | tee -a "${LOG}"
  cp build/reports/eval/ranking_variants.md "${OUT}/" 2>/dev/null
fi

log "сбор ответов: 4 вопроса параллельно, диалоги по порядку"
./gradlew evalTest --tests '*EndToEndCollectEvalTest' -Peval.parallelism=4 2>&1 | grep -E "Сбор ответов|Прогон остановлен|FAILED" | tee -a "${LOG}"
cp build/reports/eval/e2e_answers.jsonl "${OUT}/"
log "ответы собраны: $(wc -l < "${OUT}/e2e_answers.jsonl") строк"

log "судья ${QWEN_JUDGE_MODEL}, 4 ответа параллельно"
rm -rf build/reports/eval_judge
./gradlew evalTest --tests '*EndToEndJudgeEvalTest' -Peval.profile=qwen -Peval.parallelism=4 \
  -Peval.answers="${OUT}/e2e_answers.jsonl" -Peval.judgeDir=build/reports/eval_judge 2>&1 | grep -E "Судья|FAILED" | tee -a "${LOG}"
cp build/reports/eval_judge/e2e_report.md build/reports/eval_judge/e2e_judged.jsonl "${OUT}/" 2>/dev/null
head -20 "${OUT}/e2e_report.md" | tee -a "${LOG}"
log "=== ГОТОВО: ${OUT} ==="
