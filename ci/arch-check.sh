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

# ⑤ E-71 Properties 前缀覆盖（BG-10 硬门：每框架 ≥1 @ConfigurationProperties(prefix="agentic.<module>")；
#    既有 travel.* 键零触碰由红线⑧人工纪律+测试守卫，本门只查新增声明面在位）
for m in agentic-framework-*; do
  n=$(grep -rl '@ConfigurationProperties(prefix = "agentic\.' "$m/src/main" 2>/dev/null | wc -l || true)
  echo "E-71 gate: $m agentic.* Properties=$n"
  [ "$n" -ge 1 ] || { echo "E-71 properties violation in $m: 0 agentic.* @ConfigurationProperties"; FAIL=1; }
done

# ⑥ E-73 三注解覆盖（BG-10 硬门：AutoConfig 类级=复合注解 @ConditionalOnAgentic* 或
#    @ConditionalOnClass+@ConditionalOnProperty 双条件；AutoConfiguration 文件内每 @Bean 带
#    @ConditionalOnMissingBean。作用域裁决（BG-10 审计）：E-73 参照 RedisAutoConfiguration=
#    AutoConfiguration 自身 @Bean 面；业务迁移 @Configuration（RedissonLockConfig 的
#    travel.lock.redisson 条件接管/ChatCancellationPubSubConfig）守卫=其显式条件（E-33），
#    强加 MissingBean=改语义违功能不变红线——不入本门）
for m in agentic-framework-*; do
  ac=$(find "$m/src/main" -name "*AutoConfiguration.java" 2>/dev/null | head -1 || true)
  if [ -z "$ac" ]; then
    echo "E-73 violation in $m: no AutoConfiguration class"; FAIL=1; continue
  fi
  comp=$(grep -c "@ConditionalOnAgentic" "$ac" 2>/dev/null || true)
  cls=$(grep -c "@ConditionalOnClass" "$ac" 2>/dev/null || true)
  prop=$(grep -c "@ConditionalOnProperty" "$ac" 2>/dev/null || true)
  if [ "$comp" -ge 1 ] || { [ "$cls" -ge 1 ] && [ "$prop" -ge 1 ]; }; then
    :
  else
    echo "E-73 conditional violation in $m ($ac): comp=$comp class=$cls property=$prop"; FAIL=1
  fi
  beans=$(grep -cn "^[[:space:]]*@Bean" "$ac" 2>/dev/null || true)
  guarded=$(grep -c "@ConditionalOnMissingBean" "$ac" 2>/dev/null || true)
  echo "E-73 gate: $m autoco beans=$beans guarded=$guarded"
  [ "$guarded" -ge "$beans" ] || { echo "E-73 missingBean violation in $m: beans=$beans guarded=$guarded"; FAIL=1; }
done

if [ "$FAIL" -eq 0 ]; then
  echo "arch OK"
else
  echo "arch check FAILED"
fi
exit "$FAIL"
