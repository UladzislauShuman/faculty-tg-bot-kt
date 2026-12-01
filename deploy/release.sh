#!/usr/bin/env bash
# Разрешённая команда отдельного SSH-ключа. Обновляет единственный процесс long polling.
set -euo pipefail
cd /opt/fpmi
sha=${SSH_ORIGINAL_COMMAND:-${1:-}}
[[ $sha =~ ^[a-f0-9]{40}$ ]] || { echo 'Ожидается полный SHA коммита'; exit 2; }
exec 9>.release.lock
flock -n 9 || { echo 'Уже идёт выпуск'; exit 1; }
export BOT_IMAGE="ghcr.io/uladzislaushuman/faculty-tg-bot-kt:sha-$sha"
compose=(docker compose -p fpmi-prod -f docker-compose.yml -f compose.vps.yml)
for file in model.onnx model.onnx_data tokenizer.json; do
  test -s "models/bge-m3/$file" || { echo "Нет файла bge-m3/$file"; exit 1; }
done
"${compose[@]}" config --quiet
"${compose[@]}" pull bot
# Перед возможной миграцией Flyway сохранить проверяемый архив. Частичный файл не публикуется.
umask 077
mkdir -p backups
dump=$(mktemp backups/.pending.XXXXXXXX)
trap 'rm -f "$dump"' EXIT
"${compose[@]}" exec -T postgres pg_dump -U fpmi -Fc fpmi_bot > "$dump"
"${compose[@]}" exec -T postgres pg_restore --list < "$dump" > /dev/null
mv "$dump" "backups/$(date -u +%Y%m%dT%H%M%SZ)-$sha.dump"
"${compose[@]}" up -d --no-build --no-deps --wait --wait-timeout 300 bot
"${compose[@]}" exec -T bot curl --retry 12 --retry-all-errors --retry-delay 5 -fsS http://127.0.0.1:8080/actuator/health/readiness
