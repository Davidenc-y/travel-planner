#!/usr/bin/env bash
# ci/50_rollback.sh —— 参数化回滚（E-58：APP_TAG 只接受 git-<sha>/<semver>，禁 latest）。
# 参数=上一可用 tag（40_deploy 失败输出中有记录）。
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

command -v docker >/dev/null || { log "docker 不可用：本脚本在 VM（docker host）执行"; exit 1; }

APP_TAG="${APP_TAG:-}"
if [ -z "${APP_TAG}" ]; then
  log "用法：APP_TAG=<上一可用tag> bash ci/50_rollback.sh"
  exit 1
fi
if [ "${APP_TAG}" = "latest" ]; then
  log "E-58：禁止以 latest 回滚"
  exit 1
fi
export APP_TAG REGISTRY_ADDR

log "rollback → tag=${APP_TAG}"
docker compose -f ci/deploy/docker-compose.app.yml up -d
sleep 10
for p in 8081 8082 8083; do
  if ! curl -fsS "http://127.0.0.1:${p}/actuator/health" >/dev/null 2>&1; then
    log "health fail :${p}（回滚后仍未恢复，人工介入）"
    exit 1
  fi
done
log "OK：rollback healthy @ ${APP_TAG}"
