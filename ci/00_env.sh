#!/usr/bin/env bash
# ci/00_env.sh —— 版本与环境单源（所有脚本 source 它；Jenkins/GitHub/本地三态同源）
# E-57：本目录零密钥——运行时凭据一律 .env（本地）或 runner secrets；
# registry 地址缺省内网值，可 env 覆盖（E-58 部署/回滚脚本只引用 sha/semver tag）。
set -euo pipefail

export CI_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export GIT_SHA="$(git -C "$CI_ROOT" rev-parse --short HEAD)"
export APP_VERSION="${APP_VERSION:-2.0.7.47}"          # 语义版本（发版时改此或注入）
export REGISTRY_ADDR="${REGISTRY_ADDR:-192.168.253.129:5000}"
export JVM_MEM="${JVM_MEM:--Xms256m -Xmx512m}"
export MVN_FLAGS="-B -T 1C -DskipTests"

# BD-2 注：CI/容器形态 travel.lock.setnx.enabled 维持缺省 false（现状等价）；
# 双实例部署要开启时注入等价键 TRAVEL_LOCK_SETNX_ENABLED=true（Spring 宽松绑定），
# 勿改入库 yml（local-profile 段仅本地形态生效）。

log() { echo "[ci $(date +%H:%M:%S)] $*"; }
