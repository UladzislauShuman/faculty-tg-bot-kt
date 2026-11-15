#!/bin/bash
# Окружение стека нагрузочного теста ragload (ADR-014). Подключается командой source из run-load.sh и load-stack-down.sh.
# У стека свои секреты (пароль Postgres, секрет хеша, ключ HTTP-входа): создаются один раз в load-test/build/ и не печатаются.
# rag/.env стек не подключает: переменные рабочего бота (токен Telegram, модели, профиль промптов) в тест не попадают.
# Режиму B (--real-llm) нужны оттуда только QWEN_API_KEY и QWEN_BASE_URL: их берёт run-load.sh функцией env_value.
LOAD_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RAG_ROOT="$(cd "${LOAD_ROOT}/../rag" && pwd)"

# Одна переменная из rag/.env без подключения всего файла. Значение не печатается.
env_value() {
  [ -f "${RAG_ROOT}/.env" ] && grep -E "^$1=" "${RAG_ROOT}/.env" | tail -1 | cut -d= -f2- | sed -e 's/^"//' -e 's/"$//'
}

# Секрет стека: читается из файла, при первом запуске создаётся случайным.
load_secret() {
  local file="${LOAD_ROOT}/build/$1"
  if [ ! -s "${file}" ]; then
    mkdir -p "${LOAD_ROOT}/build"
    (umask 077; LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 40 > "${file}")
  fi
  cat "${file}"
}

# Имя проекта compose и порт бота на хосте: не пересекаются со стеком прогонов качества ragtest6 (порт 8080).
export P="ragload"
export BOT_PORT="${LOAD_BOT_PORT:-8081}"
export STUB_PORT="${LOAD_STUB_PORT:-8089}"
export BOT_PROFILES="docker,qwen"
export BOT_HTTP_ENABLED=true
export BOT_TELEGRAM_ENABLED=false
# Цепочка моделей как в работе: при отказе первой модели роль идёт к следующей.
export BOT_LLM_RESILIENCE_FALLBACK_ENABLED="${LOAD_FALLBACK:-true}"

export POSTGRES_PASSWORD; POSTGRES_PASSWORD="$(load_secret load-postgres-password)"
export BOT_HASH_SECRET; BOT_HASH_SECRET="$(load_secret load-hash-secret)"
export BOT_HTTP_API_KEY; BOT_HTTP_API_KEY="$(load_secret load-api-key)"
export LOAD_API_KEY="${BOT_HTTP_API_KEY}"

# Файлы compose: основной файл бота и наложение теста. Дополнительные наложения добавляет run-load.sh.
COMPOSE_FILES=(-f "${RAG_ROOT}/docker-compose.yml" -f "${LOAD_ROOT}/compose/load-override.yml")
