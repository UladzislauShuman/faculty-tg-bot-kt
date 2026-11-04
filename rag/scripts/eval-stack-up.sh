#!/bin/bash
# Запуск бота для прогона: сборка и запуск стека ragtest6 с наложением настроек прогона, ожидание готовности.
#   bash scripts/eval-stack-up.sh <файл наложения compose с настройками прогона>
# Индекс берётся существующий (тома ragtest6). Telegram выключен, ночная индексация выключена (scripts/eval-override.yml).
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
EXTRA="${1:?Укажите файл наложения compose с настройками прогона}"
# Без аргументов: подключённый eval-env.sh только задаёт переменные и не запускает команду.
set --
source "${ROOT}/scripts/eval-env.sh"
cd "${ROOT}" || exit 1
echo "[$(date +%H:%M:%S)] сборка и запуск стека ${P}: модель ответа ${QWEN_MODEL}, классификатор ${QWEN_FAST_MODEL}"
docker compose -p "${P}" -f docker-compose.yml -f scripts/eval-override.yml -f "${EXTRA}" up -d --build || exit 1
n=0
until curl -fs localhost:8080/actuator/health/readiness >/dev/null 2>&1; do
  sleep 5; n=$((n+5))
  [ $((n % 30)) -eq 0 ] && echo "[$(date +%H:%M:%S)] жду готовности бота, ${n} с"
  [ ${n} -ge 600 ] && { echo "Бот не готов за 600 с"; docker logs --tail 30 "${P}-bot-1" 2>&1 | grep -v "^WARNING"; exit 1; }
done
echo "[$(date +%H:%M:%S)] бот готов: $(docker logs "${P}-bot-1" 2>&1 | grep -o 'База знаний готова: [0-9]* фрагментов' | tail -1)"
