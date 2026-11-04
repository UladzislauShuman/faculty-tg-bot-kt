#!/bin/bash
# Проверка пула моделей Qwen: один короткий запрос к каждой модели из цепочек application-qwen.yaml (≈ 30 токенов на модель).
# Показывает, какие модели живы, у каких кончился бесплатный пакет, какие не принимают enable_thinking. Запускать перед прогоном:
#   bash scripts/probe-models.sh                    # все модели из цепочек
#   bash scripts/probe-models.sh qwen3.7-flash glm-5.2   # только названные
# Ключ берётся из rag/.env и не печатается.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[ -f "${ROOT}/.env" ] || { echo "Нет файла ${ROOT}/.env"; exit 1; }
set -a; source "${ROOT}/.env"; set +a
: "${QWEN_API_KEY:?QWEN_API_KEY не задан в .env}"
BASE="${QWEN_BASE_URL:-https://dashscope-intl.aliyuncs.com/compatible-mode/v1}"
if [ $# -gt 0 ]; then
  MODELS="$*"
else
  # Имена из цепочек: и явные, и значения по умолчанию у переменных (${QWEN_MODEL:qwen3.7-plus} → qwen3.7-plus).
  MODELS=$(grep -o 'model: "[^"]*"' "${ROOT}/src/main/resources/application-qwen.yaml" \
    | sed -E 's/model: "//; s/"$//; s/^\$\{[A-Z_]+:(.*)\}$/\1/' | sort -u)
fi
printf '%-24s %-6s %s\n' "Модель" "HTTP" "Результат"
for MODEL in $MODELS; do
  BODY="{\"model\":\"${MODEL}\",\"messages\":[{\"role\":\"user\",\"content\":\"Reply with one word: ok\"}],\"max_tokens\":10,\"enable_thinking\":false}"
  RESPONSE=$(curl -s -m 60 -w '\n%{http_code}' "${BASE%/}/chat/completions" \
    -H "Authorization: Bearer ${QWEN_API_KEY}" -H "Content-Type: application/json" -d "${BODY}")
  CODE=$(printf '%s' "${RESPONSE}" | tail -n1)
  RESULT=$(printf '%s' "${RESPONSE}" | sed '$d' | python3 -c '
import json, sys
try:
    d = json.loads(sys.stdin.read())
except Exception:
    print("ответ не JSON"); sys.exit()
if "choices" in d:
    print("живая: «%s», токены %s" % (d["choices"][0]["message"].get("content", "").strip()[:20], d.get("usage", {}).get("total_tokens")))
else:
    e = d.get("error", d)
    print("ошибка: %s" % (e.get("code") or e.get("type") or str(e)[:80]))
')
  printf '%-24s %-6s %s\n' "${MODEL}" "${CODE}" "${RESULT}"
done
