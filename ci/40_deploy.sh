#!/usr/bin/env bash
# ci/40_deploy.sh —— 参数化部署（E-58：APP_TAG 只接受 git-<sha>/<semver>，禁 latest）。
# 在 VM（docker host）执行；健康轮询=宿主侧 curl 三后端 60×3s（VM 实弹：Spring 冷启 >90s，30 次窗口过短误报 FAIL）。
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

command -v docker >/dev/null || { log "docker 不可用：本脚本在 VM（docker host）执行"; exit 1; }

APP_TAG="${APP_TAG:-git-${GIT_SHA}}"
if [ "${APP_TAG}" = "latest" ]; then
  log "E-58：禁止以 latest 部署（用 git-<sha> 或 semver tag）"
  exit 1
fi
export APP_TAG REGISTRY_ADDR

log "deploy tag=${APP_TAG} @ ${REGISTRY_ADDR}"
docker compose -f ci/deploy/docker-compose.app.yml up -d

log "health poll（60 × 3s，三后端 8081/8082/8083）"
ok=0
for _ in $(seq 1 60); do
  up=0
  for p in 8081 8082 8083; do
    if curl -fsS "http://127.0.0.1:${p}/actuator/health" >/dev/null 2>&1; then
      up=$((up + 1))
    fi
  done
  if [ "${up}" -eq 3 ]; then
    ok=1
    break
  fi
  sleep 3
done
if [ "${ok}" -ne 1 ]; then
  log "HEALTH FAIL（180s 内未 3/3）：tag=${APP_TAG}；回滚：APP_TAG=<上一可用tag> bash ci/50_rollback.sh"
  exit 1
fi
log "OK：3/3 healthy @ tag=${APP_TAG}"
