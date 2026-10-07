#!/usr/bin/env bash
# ci/20_docker_build.sh —— 镜像构建 ×4（planning/knowledge/stream-gateway 三服务 + frontend；
# 在有 docker 的机器执行（VM 实弹归审计窗）：bash ci/20_docker_build.sh
# E-58：git-<sha>/<semver>/latest 三 tag 构建期一次打齐，30_push 三 tag 同推。
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

command -v docker >/dev/null || { log "docker 不可用：本脚本需在有 docker 的机器（VM）执行"; exit 1; }

cd "$CI_ROOT"
for m in travel-planning travel-knowledge travel-stream-gateway; do
  log "docker build ${m}"
  docker build -f ci/docker/Dockerfile.service --build-arg MODULE="${m}" \
    -t "${REGISTRY_ADDR}/${m}:git-${GIT_SHA}" \
    -t "${REGISTRY_ADDR}/${m}:${APP_VERSION}" \
    -t "${REGISTRY_ADDR}/${m}:latest" .
done
log "docker build travel-frontend"
docker build -f ci/docker/Dockerfile.frontend \
  -t "${REGISTRY_ADDR}/travel-frontend:git-${GIT_SHA}" \
  -t "${REGISTRY_ADDR}/travel-frontend:${APP_VERSION}" \
  -t "${REGISTRY_ADDR}/travel-frontend:latest" .
log "OK (4 images × 3 tags @ ${GIT_SHA})"
