#!/usr/bin/env bash
# ci/11_frontend_build.sh —— 前端安装+构建（不跑 vitest，保持 CI 轻量；vitest 由本地闸门承担）
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

log "frontend build @ $GIT_SHA"
(cd "$CI_ROOT/travel-frontend/next-app" && npm ci --no-audit --no-fund && npm run build)
log "OK"
