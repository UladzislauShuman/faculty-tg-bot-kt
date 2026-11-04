#!/bin/bash
# Проверка подключения к Qwen: один короткий запрос, печатает адрес, модель, код ответа, ответ модели и число токенов.
# Сам загружает ../.env (папка rag/), поэтому запускать можно откуда угодно и без "source .env":
#   bash scripts/check-qwen.sh                 # модель из QWEN_MODEL
#   bash scripts/check-qwen.sh qwen3.7-flash   # любая другая модель
# Ключ нигде не печатается: показываются только длина и начало (sk-ws-), чтобы заметить опечатку.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ -f "${ROOT}/.env" ]; then
  set -a
  # shellcheck disable=SC1091
  source "${ROOT}/.env"
  set +a
else
  echo "Файл ${ROOT}/.env не найден"
  exit 1
fi
: "${QWEN_API_KEY:?QWEN_API_KEY не задан в .env}"
: "${QWEN_BASE_URL:?QWEN_BASE_URL не задан в .env}"
MODEL="${1:-${QWEN_MODEL:-qwen3.7-plus}}"
echo "Адрес:  ${QWEN_BASE_URL}"
echo "Модель: ${MODEL}"
echo "Ключ:   начало «${QWEN_API_KEY:0:6}», длина ${#QWEN_API_KEY}"
BODY=$(cat <<JSON
{"model":"${MODEL}","messages":[{"role":"user","content":"Reply with one word: ok"}],"max_tokens":20,"enable_thinking":false}
JSON
)
RESPONSE=$(curl -s -m 60 -w '\n%{http_code}' "${QWEN_BASE_URL%/}/chat/completions" \
  -H "Authorization: Bearer ${QWEN_API_KEY}" -H "Content-Type: application/json" -d "${BODY}")
CODE=$(printf '%s' "${RESPONSE}" | tail -n1)
JSON_BODY=$(printf '%s' "${RESPONSE}" | sed '$d')
echo "HTTP:   ${CODE}"
printf '%s' "${JSON_BODY}" | python3 -c '
import json, sys
raw = sys.stdin.read()
try:
    d = json.loads(raw)
except Exception:
    print("Ответ не JSON:", raw[:300]); sys.exit(1)
if "choices" in d:
    print("Ответ модели:", d["choices"][0]["message"]["content"])
    print("Токены:", d.get("usage"))
else:
    print("Ошибка:", json.dumps(d, ensure_ascii=False)[:500])
'
