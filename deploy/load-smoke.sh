#!/usr/bin/env bash
# Запуск ограниченного сценария только на выделенном тестовом стенде с подготовленным индексом.
set -euo pipefail
cd /opt/fpmi-test/load-test
[[ $(git rev-parse HEAD) == "${SSH_ORIGINAL_COMMAND:?нужен SHA тестируемой версии}" ]]
git diff --quiet HEAD -- ../rag .
bash scripts/run-load.sh stairs --vps \
  -Pload.scenarios.stairs.levels=1,2 -Pload.scenarios.stairs.level-duration=1m
