#!/usr/bin/env bash
# ci/arch-check.sh —— BE-12 架构守卫固化（E-60/E-64；方案附录 A 脚本基线 + 三扩展）
# 扩展①（修订②）：守卫模块清单显式含 travel-ai-gateway（glob 漏补）。
# 扩展②（R15/R17 判例）：com.travel.memory 根为 E-60 禁包，但 agentic-framework-memory
#   自身按 E-61 中性包同包平移合法持有 com.travel.memory.{sessionstore,shortterm,knowledge,config}
#   ——对该模块仅禁留守包（anchor/longterm/prompt/repository/MemoryFacade）。
# 扩展③：模块依赖矩阵——框架模块禁依赖业务模块（planning/knowledge/chat-domain/crawl/gateway 消费面除外）。
set -euo pipefail
cd "$(dirname "$0")/.."

FAIL=0
MODULES=$(ls -d agentic-framework-* 2>/dev/null; echo travel-ai-gateway)

# ① E-60：业务 import 扫描（双查之一）
for m in $MODULES; do
  if [ "$m" = "agentic-framework-memory" ]; then
    hits=$(grep -rnE "import com\.travel\.(planning|knowledge|crawl|stream)|import com\.travel\.memory\.(anchor|longterm|prompt|repository|MemoryFacade)" "$m/src/main" 2>/dev/null | wc -l || true)
  else
    hits=$(grep -rnE "import com\.travel\.(planning|knowledge|memory|crawl|stream)" "$m/src/main" 2>/dev/null | wc -l || true)
  fi
  [ "$hits" -eq 0 ] || { echo "E-60 import violation in $m: $hits"; FAIL=1; }
done

# ② E-60：业务命名包双查之二（框架模块禁含 com.travel.{planning,knowledge} 包）
for m in $MODULES; do
  hits=$(grep -rlE "package com\.travel\.(planning|knowledge)\." "$m/src/main" 2>/dev/null | wc -l || true)
  [ "$hits" -eq 0 ] || { echo "E-60 package violation in $m: $hits"; FAIL=1; }
done

# ③ E-64：依赖矩阵——框架模块禁依赖业务模块
for p in agentic-framework-*/pom.xml; do
  hits=$(grep -cE "<artifactId>(travel-planning|travel-knowledge|travel-chat-domain|travel-crawl|travel-stream-gateway|travel-memory)</artifactId>" "$p" || true)
  [ "$hits" -eq 0 ] || { echo "dependency-matrix violation in $p: $hits"; FAIL=1; }
done

if [ "$FAIL" -eq 0 ]; then
  echo "arch OK"
else
  echo "arch check FAILED"
fi
exit "$FAIL"
