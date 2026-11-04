#!/bin/bash
# Запуск проверок качества на Qwen: сам загружает rag/.env (ключ в журнал не печатается) и вызывает Gradle с профилем qwen.
# Примеры:
#   bash scripts/eval-qwen.sh '*ClassifierEvalTest'                       # классификатор веток на Qwen (около 0,05 $)
#   bash scripts/eval-qwen.sh '*EndToEndJudgeEvalTest'                     # судья на Qwen (нужны собранные ответы)
set -eu
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[ -f "${ROOT}/.env" ] || { echo "Нет файла ${ROOT}/.env"; exit 1; }
set -a; source "${ROOT}/.env"; set +a
: "${QWEN_API_KEY:?QWEN_API_KEY не задан в .env}"
cd "${ROOT}"
./gradlew evalTest --tests "${1:?Укажите тест, например '*ClassifierEvalTest'}" -Peval.profile=qwen
