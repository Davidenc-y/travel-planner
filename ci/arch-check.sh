#!/usr/bin/env bash
# ci/arch-check.sh —— BE-12 架构守卫固化（E-60/E-64；方案附录 A 脚本基线 + 三扩展）
#   + BF 批【闸门 A】E-66 升级（2026-10-08，基线 14485bd）：
#   扩展④（E-66）：框架模块（agentic-framework-* + travel-ai-gateway）src/main 零 com.travel
#   前缀包——取代原扩展②（E-60 业务命名包双查之二，E-66 严格覆盖之）；扩展②的 memory
#   特例分支（E-61 中性包同包平移合法持有 com.travel.memory.*）随 BF-4 包名统一完成而废止。
#   扩展⑤（E-67 SPI 活化度，报告态）：闸门 A 仅计数输出不 FAIL（SPI implements 于 BF-6~8
#   落地，闸门 A 硬查=自锁矛盾）；闸门 B 升格硬门（E-67 时点=批末）。
# 扩展①（修订②）：守卫模块清单显式含 travel-ai-gateway（glob 漏补）。
# 扩展③：模块依赖矩阵——框架模块禁依赖业务模块（planning/knowledge/chat-domain/crawl/gateway 消费面除外）。
set -euo pipefail
cd "$(dirname "$0")/.."

FAIL=0
MODULES=$(ls -d agentic-framework-* 2>/dev/null; echo travel-ai-gateway)

# ① E-60：业务 import 扫描（双查之一；中性 com.travel.common/core 的 import 不在禁列——E-66 管包不管 import）
for m in $MODULES; do
  hits=$(grep -rnE "import com\.travel\.(planning|knowledge|memory|crawl|stream)" "$m/src/main" 2>/dev/null | wc -l || true)
  [ "$hits" -eq 0 ] || { echo "E-60 import violation in $m: $hits"; FAIL=1; }
done

# ② E-66：框架包名统一——src/main 零 com.travel 前缀包（闸门 A 升级，P0 ⑴ 机械验收）
for m in $MODULES; do
  hits=$(find "$m/src/main" -path "*/com/travel/*" -name "*.java" 2>/dev/null | wc -l || true)
  [ "$hits" -eq 0 ] || { echo "E-66 com.travel package violation in $m: $hits"; FAIL=1; }
done

# ③ E-64：依赖矩阵——框架模块禁依赖业务模块
for p in agentic-framework-*/pom.xml; do
  hits=$(grep -cE "<artifactId>(travel-planning|travel-knowledge|travel-chat-domain|travel-crawl|travel-stream-gateway|travel-memory)</artifactId>" "$p" || true)
  [ "$hits" -eq 0 ] || { echo "dependency-matrix violation in $p: $hits"; FAIL=1; }
done

# ④ E-67 SPI 活化度（闸门 B 起硬门：每 SPI ≥1 生产 implements；WorkflowNode 在册+活化）
for spi in Retriever GatePolicy EtlChannel MemorySlot; do
  n=$(grep -rlE "implements [^;{]*\b$spi\b" agentic-framework-*/src/main travel-*/src/main 2>/dev/null | wc -l || true)
  echo "E-67 gate: SPI $spi implements=$n"
  [ "$n" -ge 1 ] || { echo "E-67 SPI activation violation: $spi has 0 production implements"; FAIL=1; }
done
wf=$(find agentic-framework-workflow/src/main -name "WorkflowNode.java" 2>/dev/null | head -1 || true)
if [ -n "$wf" ]; then
  wn=$(grep -rlE "implements [^;{]*\bWorkflowNode\b" agentic-framework-*/src/main travel-*/src/main 2>/dev/null | wc -l || true)
  echo "E-67 gate: SPI WorkflowNode exists, implements=$wn"
  [ "$wn" -ge 1 ] || { echo "E-67 SPI activation violation: WorkflowNode has 0 production implements"; FAIL=1; }
else
  echo "E-67 gate: SPI WorkflowNode MISSING"; FAIL=1
fi

if [ "$FAIL" -eq 0 ]; then
  echo "arch OK"
else
  echo "arch check FAILED"
fi
exit "$FAIL"
