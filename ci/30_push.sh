#!/usr/bin/env bash
# ci/30_push.sh —— 镜像推送：三 tag 同推（E-58：git-<sha>/<semver>/latest 缺一不可）。
# 在有 docker 且可达 registry 的机器执行（VM 实弹归审计窗）。
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

command -v docker >/dev/null || { log "docker 不可用：本脚本需在有 docker 的机器（VM）执行"; exit 1; }

for m in travel-planning travel-knowledge travel-stream-gateway travel-frontend; do
  for tag in "git-${GIT_SHA}" "${APP_VERSION}" "latest"; do
    log "docker push ${REGISTRY_ADDR}/${m}:${tag}"
    docker push "${REGISTRY_ADDR}/${m}:${tag}"
  done
done
log "OK (4 images × 3 tags pushed to ${REGISTRY_ADDR})"
