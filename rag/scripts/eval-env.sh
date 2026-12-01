#!/bin/bash
# Окружение для команд прогона (студия прогонов, eval-studio): переменные из rag/.env, секреты стека из уже созданных контейнеров
# (том Postgres создан с их паролем), модели прогона поверх .env. Ключи в вывод не печатаются.
#   bash scripts/eval-env.sh <команда …>   — запускает команду в этом окружении;
#   source scripts/eval-env.sh             — только задаёт переменные (так делает eval-stack-up.sh).
# Модели и резерв задаёт студия: STUDIO_QWEN_MODEL, STUDIO_QWEN_FAST_MODEL, STUDIO_QWEN_JUDGE_MODEL, STUDIO_FALLBACK, STUDIO_PROFILES.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT}" || exit 1
[ -f ./.env ] || { echo "Нет файла ${ROOT}/.env"; exit 1; }
set -a; source ./.env; set +a
P="${STUDIO_COMPOSE_PROJECT:-ragtest6}"
secret() { docker inspect "$1" --format '{{range .Config.Env}}{{println .}}{{end}}' 2>/dev/null | grep "^$2=" | head -1 | cut -d= -f2-; }
from_container="$(secret "${P}-postgres-1" POSTGRES_PASSWORD)"; POSTGRES_PASSWORD="${from_container:-${POSTGRES_PASSWORD:-}}"
from_container="$(secret "${P}-bot-1" BOT_HASH_SECRET)"; BOT_HASH_SECRET="${from_container:-${BOT_HASH_SECRET:-}}"
from_container="$(secret "${P}-bot-1" BOT_HTTP_API_KEY)"; BOT_HTTP_API_KEY="${from_container:-${BOT_HTTP_API_KEY:-}}"
export POSTGRES_PASSWORD BOT_HASH_SECRET BOT_HTTP_API_KEY EVAL_API_KEY="${BOT_HTTP_API_KEY}"
export BOT_PROFILES="${STUDIO_PROFILES:-docker,qwen}" BOT_HTTP_ENABLED=true BOT_TELEGRAM_ENABLED=false
export BOT_LLM_RESILIENCE_FALLBACK_ENABLED="${STUDIO_FALLBACK:-false}"
export QWEN_MODEL="${STUDIO_QWEN_MODEL:-${QWEN_MODEL:-}}" QWEN_FAST_MODEL="${STUDIO_QWEN_FAST_MODEL:-${QWEN_FAST_MODEL:-}}"
export QWEN_JUDGE_MODEL="${STUDIO_QWEN_JUDGE_MODEL:-${QWEN_JUDGE_MODEL:-}}"
if [ $# -gt 0 ]; then
  exec "$@"
fi
