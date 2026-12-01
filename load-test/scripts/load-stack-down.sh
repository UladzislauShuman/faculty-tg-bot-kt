#!/bin/bash
# Остановить стек нагрузочного теста ragload. Тома (индекс Qdrant, база Postgres) остаются: следующий запуск их переиспользует.
# Удалить и тома: docker compose -p ragload … down -v (индекс скопируется из ragtest6 заново).
set -u
source "$(dirname "${BASH_SOURCE[0]}")/load-env.sh" || exit 1
docker compose -p "${P}" "${COMPOSE_FILES[@]}" -f "${LOAD_ROOT}/compose/vps-override.yml" down
