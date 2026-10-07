#!/usr/bin/env bash
# ci/10_backend_build.sh —— 后端全模块打包（jar 落各模块 target/；模块清单以根 pom <modules> 为准）
set -euo pipefail
source "$(dirname "$0")/00_env.sh"

log "backend build @ $GIT_SHA"
(cd "$CI_ROOT" && mvn $MVN_FLAGS package)
log "OK"
