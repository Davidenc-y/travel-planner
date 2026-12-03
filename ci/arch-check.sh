#!/usr/bin/env bash
# ci/arch-check.sh —— BE-12 架构守卫固化（E-60/E-64；方案附录 A 脚本基线 + 三扩展）
#   + BF 批【闸门 A】E-66 升级（2026-10-08，基线 14485bd）：
#   扩展④（E-66）：框架模块（agentic-framework-* + agentic-framework-gateway）src/main 零 com.travel
#   前缀包——取代原扩展②（E-60 业务命名包双查之二，E-66 严格覆盖之）；扩展②的 memory
#   特例分支（E-61 中性包同包平移合法持有 com.travel.memory.*）随 BF-4 包名统一完成而废止。
#   扩展⑤（E-67 SPI 活化度，报告态）：闸门 A 仅计数输出不 FAIL（SPI implements 于 BF-6~8
#   落地，闸门 A 硬查=自锁矛盾）；闸门 B 升格硬门（E-67 时点=批末）。
# 扩展①（修订②）：守卫模块清单显式含 agentic-framework-gateway（glob 漏补）。
# 扩展③：模块依赖矩阵——框架模块禁依赖业务模块（planning/knowledge/chat-domain/crawl/gateway 消费面除外）。
set -euo pipefail
cd "$(dirname "$0")/.."

FAIL=0
MODULES=$(ls -d agentic-framework-* 2>/dev/null; echo agentic-framework-gateway)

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

# ③b E-106：框架 pom 零业务依赖（BR-2，2026-10-14）——<dependencies> 面 travel-* 坐标=0
#   FAIL-gate（parent 块 travel-planner 豁免；XML 注释剥离防误报——BL-1b 等溯源注释合法提及 travel-*）
python - <<'PYEOF' || FAIL=1
import glob, re, sys
bad = []
for p in sorted(glob.glob('agentic-framework-*/pom.xml')):
    txt = open(p, encoding='utf-8').read()
    txt = re.sub(r'<!--.*?-->', '', txt, flags=re.S)
    deps = re.findall(r'<artifactId>(travel-[^<]+)</artifactId>', txt)
    hits = [d for d in deps if d != 'travel-planner']
    if hits:
        bad.append((p, hits))
for p, hits in bad:
    print('E-106 framework pom travel-* violation in %s: %s' % (p, hits))
sys.exit(1 if bad else 0)
PYEOF
echo "E-106 gate: framework pom travel-* coordinates = 0 (BR-2 FAIL-gate)"

# ④ E-67 SPI 活化度（闸门 B 起硬门：每 SPI ≥1 生产 implements；WorkflowNode 在册+活化）
#   BW-12 修订（2026-10-20，执行段 E-118 留档）：Retriever SPI 已随 BW-9a 死角色终清删除
#   （RagDispatcher.retrieversBySegment 零检索调用实证+Naive/Hybrid 面删除），门清单同步去 Retriever。
#   CN 审计修订（2026-11-14，audit-fix）：MemorySlot SPI 已随 CL-C6 用户裁决（2026-11-04）
#   接口+契约测试+implements 面全删（CN-I1 复核=全仓仅 DefaultMemoryFacade javadoc 一处提及），
#   门清单同步去 MemorySlot——门陈旧 vs 既定退役裁决，非代码违规。
for spi in GatePolicy EtlChannel; do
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
# BL 闸门 A 裁定：agentic-framework-core=命名空间基座（spring.factories ApplicationContextInitializer
# 通道，R5/P0㉒——非 AutoConfiguration/Properties 形态模块），E-71/73 口径不适配，豁免登记。
INITIALIZER_ONLY_MODULES=" agentic-framework-core agentic-framework-structquery "
for m in agentic-framework-*; do
  case "$INITIALIZER_ONLY_MODULES" in *" $m "*) echo "E-71 gate: $m initializer-only (exempt)"; continue;; esac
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
  case "$INITIALIZER_ONLY_MODULES" in *" $m "*) echo "E-73 gate: $m initializer-only (exempt)"; continue;; esac
  # CH-audit1: Properties-only AutoConfig（零 @Bean）无条件=Spring Boot 标准模式（@EnableConfigurationProperties 不需条件）——豁免
  ac=$(find "$m/src/main" -name "*AutoConfiguration.java" 2>/dev/null | while read f; do
    beans=$(grep -c "@Bean" "$f" 2>/dev/null || true)
    if [ "$beans" -ge 1 ]; then echo "$f"; break; fi
  done | head -1)
  if [ -z "$ac" ]; then
    # 所有 AutoConfig 均 Properties-only → 取第一个做 head 检查但不设 FAIL（无 @Bean=无需条件）
    ac=$(find "$m/src/main" -name "*AutoConfiguration.java" 2>/dev/null | head -1 || true)
    if [ -n "$ac" ]; then
      echo "E-73 gate: $m Properties-only AutoConfig (exempt: no @Bean methods)"
      continue
    fi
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

# ⑧ E-76/E-77/E-78 包结构守卫（BH-10 2026-10-10）：
#   E-76 深度=业务根包下≤2 级（斜杠层 5）/框架≤3 级（7）；E-78 单包≤15 类；
#   E-77 根包纯净=业务模块硬门。框架根 SPI/Properties/AutoConfig 根置位=BG/BF 既有形态
#   （闸门 A 2026-10-10 搁置披露待审计裁决）→ E-77 框架侧暂豁免。
#   E-78 已知豁免：travel-common.entity=16 类（批前既有，闸门 A 搁置披露同上）。
# ⑧ E-76/E-77/E-78 包结构守卫（BH-10 2026-10-10；python 单进程免疫 set -e/pipefail 管道陷阱）：
#   E-76 深度=业务根包下≤2 级/框架≤3 级；E-78 单包≤15 类；E-77 根包纯净=业务模块硬门。
#   框架根 SPI/Properties/AutoConfig 根置位=BG/BF 既有形态（闸门 A 搁置披露待审计）→ E-77 框架侧豁免。
#   E-78 已知豁免：travel-common.entity=16 类（批前既有，闸门 A 搁置披露同上）。
PY=python
command -v python >/dev/null 2>&1 || PY=python3
"$PY" - <<'PYEOF' || FAIL=1
import os, sys, collections
fail = 0
EXEMPT_DENSITY = set()  # BK-9：com.travel.common.entity 条目删（BH-11 拆 7 子包后根空=过期）
EXEMPT_DENSITY.add('com.travel.domain.pipeline')  # CJ-gateA：15(批前)+4(CJ-B3/B5 方案白名单①授权新建 ChatPipelineStep/Context/RouteOutcome/Orchestrator)=19 超限——在册豁免机制启用（entity=16 先例同族），拆包裁决=审计段
for m in sorted(os.listdir('.')):
    j = os.path.join(m, 'src', 'main', 'java')
    if not os.path.isdir(j):
        continue
    framework = m.startswith('agentic-framework-') or m == 'agentic-framework-gateway'
    pkgs = collections.defaultdict(int)
    for dp, _, fns in os.walk(j):
        rel = os.path.relpath(dp, j).replace(os.sep, '/')
        if rel == '.':
            continue
        for fn in fns:
            if fn.endswith('.java') and fn != 'package-info.java':
                pkgs[rel] += 1
    for rel, n in sorted(pkgs.items()):
        segs = rel.split('/')
        if framework:
            root_len = 4 if segs[0] == 'com' and segs[1] == 'agentic' and segs[2] == 'framework' else 0
        else:
            root_len = 3 if segs[0] == 'com' and segs[1] == 'travel' else 0
        if not root_len:
            continue
        depth = len(segs) - root_len
        if depth > (3 if framework else 2):
            print('E-76 depth violation in %s: %s (%d levels)' % (m, rel, depth)); fail = 1
        if n > 15 and rel.replace('/', '.') not in EXEMPT_DENSITY:
            print('E-78 density violation in %s: %s=%d' % (m, rel, n)); fail = 1
    if framework:
        continue
    base = os.path.join(j, 'com', 'travel')
    if not os.path.isdir(base):
        continue
    for entry in os.listdir(base):
        rd = os.path.join(base, entry)
        if not os.path.isdir(rd):
            continue
        for fn in os.listdir(rd):
            if fn.endswith('.java') and not fn.endswith(('Application.java', 'Marker.java', 'package-info.java')):
                print('E-77 root purity violation in %s: %s' % (m, fn)); fail = 1
    print('E-76/77/78 gate: %s OK' % m)
sys.exit(1 if fail else 0)
PYEOF

# ⑪ E-89 库模块根包纯净（BJ-9 落：小四 cache/lock/async/etl；BJ-10 扩大四）：
#   根包只容 Marker（或空=AutoConfig.imports 通道无锚形态，空态合规）；
#   装配面归 config/、域类归域子包。BK-9 收紧：trace/gateway 入域（trace 根 3 类迁 core/、gateway Properties 迁 config/）。
for m in cache lock etl stream rag workflow memory trace gateway; do
  roots=$(find agentic-framework-$m/src/main/java/com/agentic/framework/$m -maxdepth 1 -name "*.java" 2>/dev/null)
  n=$(printf '%s' "$roots" | grep -c . || true)
  nonmarker=$(printf '%s\n' "$roots" | grep -v "Marker.java" | grep -c . || true)
  [ "$nonmarker" -eq 0 ] || { echo "E-89 root purity violation in $m: $n root class(es), $nonmarker non-marker"; FAIL=1; }
done
echo "E-89 gate: ten-module root purity=marker-only-or-empty (BK-9 tightened)"
# ⑨ E-86 ObjectMapper 四形态守卫（BJ-1 2026-10-10，R22 定版）：主代码禁散装 new ObjectMapper()——
#   ①业务=JsonUtils.getMapper()；②框架实例 Bean=构造注入 Boot mapper；③框架静态工具=类级
#   static final 单例+javadoc 披露；④隔离业务模块（现仅 travel-crawl）@Component=构造注入
#   Boot ObjectMapper（R22 裁决，crawl 不入豁免）。守卫口径=非 static final 行的
#   new ObjectMapper() 必须为 0（static final 行=①定义点/③单例/豁免 RedisResultCache 的
#   合法形态面）；测试树豁免。
e86_violations=$(grep -rn "new ObjectMapper()" --include="*.java" agentic-framework-*/src/main travel-*/src/main 2>/dev/null | grep -v "static final" | grep -vE ':[0-9]+:[[:space:]]*(\*|//)' || true)
e86_n=$(printf '%s' "$e86_violations" | grep -c . || true)
[ "$e86_n" -eq 0 ] || { echo "E-86 ObjectMapper violation: $e86_n"; printf '%s\n' "$e86_violations"; FAIL=1; }
echo "E-86 gate: non-static-final new ObjectMapper()=0 (R22 four-form)"

# ⑩ E-87 线程池收敛守卫（BJ-2 2026-10-10）：主代码线程池构建必须经 TravelExecutors
#   （create/createScheduled/createVirtual，构建即入 ExecutorRegistry 命名纳管）——
#   散装 Executors.new*/new ScheduledThreadPoolExecutor/new ThreadPoolExecutor 禁止；
#   豁免=AgenticExecutors 自身（工厂本体，BK-7 改名）+测试树+DaemonSchedulerHolder
#   （BU-12③ R6 授权例外：core 零 async 依赖的自持守护持有器——命名 daemon+静态注册同纪律）。
e87_violations=$(grep -rnE "Executors\.new|new ScheduledThreadPoolExecutor|new ThreadPoolExecutor" --include="*.java" agentic-framework-*/src/main travel-*/src/main 2>/dev/null | grep -v "AgenticExecutors.java" | grep -v "DaemonSchedulerHolder.java" || true)
e87_n=$(printf '%s' "$e87_violations" | grep -c . || true)
[ "$e87_n" -eq 0 ] || { echo "E-87 executor violation: $e87_n"; printf '%s\n' "$e87_violations"; FAIL=1; }
echo "E-87 gate: main-code executor construction outside AgenticExecutors=0"

# E-94（BK-7）：com.agentic.* 禁业务前缀类名（Itinerary/Attraction/Trip/Travel/Destination；Chat* 按 Spring AI 官方词表豁免）。
e94_violations=$(find agentic-framework-*/src/main -name "*.java" 2>/dev/null | grep -E "/(Itinerary|Attraction|Trip|Travel|Destination)[A-Za-z]*\.java$" || true)
e94_n=$(printf '%s' "$e94_violations" | grep -c . || true)
[ "$e94_n" -eq 0 ] || { echo "E-94 business-prefix violation: $e94_n"; printf '%s
' "$e94_violations"; FAIL=1; }
echo "E-94 gate: business-prefix class names in com.agentic.*=0 (Chat* exempt)"

# E-94b（BO-4）：标识符级守卫——com.agentic.* 主代码 @Bean 方法名 travel 前缀残留=0
#   （travelLockAspect/travelRedissonClient 族 BO-4 已改名终态；bean 名变更披露：
#    @ConditionalOnMissingBean 按类型装配不受名影响）。
e94b_violations=$(grep -rnE "public +[A-Za-z0-9_<>,.? ]+ +travel[A-Z][A-Za-z0-9]* *\(" --include="*.java" agentic-framework-*/src/main 2>/dev/null || true)
e94b_n=$(printf '%s' "$e94b_violations" | grep -c . || true)
[ "$e94b_n" -eq 0 ] || { echo "E-94b identifier violation: $e94b_n"; printf '%s
' "$e94b_violations"; FAIL=1; }
echo "E-94b gate: travel-prefixed bean method names in com.agentic.*=0"

# ⑫ E-100 字符串零容忍守卫（BM-1 2026-10-12）：框架 src/main 字符串字面量（非注释）禁
#   travel 域字面量——前缀/频道/MDC/键默认值一律经 AgenticNamespace 拼接或 agentic.* 键承载。
#   白名单=6 处 legacy Properties prefix 声明行（R6 双类形态）+ 六族 legacy 键名字符串引用
#   （键名引注如 @ConditionalOnProperty 字面量/日志引注 trace.enabled，属 R6 白名单族的键形态）
#   + travelStyle 输出契约豁免面。python 单进程（免疫 set -e/pipefail 管道陷阱）。
python - <<'PYEOF' || FAIL=1
import re, sys, glob
LEGACY_FAMILIES = ('travel.trace', 'travel.etl.change-scan', 'travel.ai.model-registry',
                   'travel.rag.web-search', 'travel.chat.stream', 'travel.chat.cancellation',
                   # CN 审计修订（2026-11-14，audit-fix）：F6 Guard 下沉携带的 legacy 双键桥键名引注
                   # （agentic.common.*+travel.common.* 双读=键名字符串引用形态，同 R6 白名单族）
                   'travel.common.prod-required')
hits = []
for path in sorted(glob.glob('agentic-framework-*/src/main/**/*.java', recursive=True)):
    code = open(path, encoding='utf-8', errors='replace').read()
    code = re.sub(r'/\*.*?\*/', '', code, flags=re.S)
    code = re.sub(r'//[^\n]*', '', code)
    for i, line in enumerate(code.splitlines(), 1):
        if '@ConfigurationProperties(prefix = "travel' in line:
            continue
        for m in re.finditer(r'"([^"\n]*)"', line):
            lit = m.group(1)
            if 'travelStyle' in lit:
                continue
            if 'travel' in lit.lower() and not any(f in lit for f in LEGACY_FAMILIES):
                hits.append(f'{path}:{i}: "{lit}"')
for h in hits:
    print('E-100 travel-literal violation:', h)
sys.exit(1 if hits else 0)
PYEOF
echo "E-100 gate: framework main-code travel literals outside whitelist=0 (BM-1; legacy-key refs exempt)"

# ⑬ E-101 metadata 中性守卫（BM-2 2026-10-12）：additional-spring-configuration-metadata.json
#   禁 travel 键"活描述"条目——旧键条目仅存 deprecation 形态（reason 必备，replacement 可选
#   但声明则须指向 json 内在案的 agentic 键）；叠键（rag.rag 等）零容忍。python 单进程。
python - <<'PYEOF' || FAIL=1
import json, sys, glob
bad = []
for path in sorted(glob.glob('*/src/main/resources/META-INF/additional-spring-configuration-metadata.json')):
    d = json.load(open(path, encoding='utf-8'))
    names = {x.get('name') for x in d.get('properties', [])}
    for x in d.get('properties', []):
        n = x.get('name', '')
        if 'travel' in n and 'deprecation' not in x:
            bad.append(f'{path}: live travel entry {n}')
        dep = x.get('deprecation') or {}
        repl = dep.get('replacement')
        if repl and repl not in names:
            bad.append(f'{path}: {n} replacement target absent: {repl}')
        if n != n.replace('rag.rag', 'rag'):
            bad.append(f'{path}: doubled-prefix entry {n}')
for b in bad:
    print('E-101 metadata violation:', b)
sys.exit(1 if bad else 0)
PYEOF
echo "E-101 gate: metadata live travel entries=0 + replacement targets resolvable + no doubled keys (BM-2)"

# ⑭ BM-6 死类双零扫描（BN 闸门 R4 硬门化 2026-10-13：report-only→FAIL-gate）：
#   R7 双零=Java 引用+资源 FQCN 联查；字符串注册面（spring.factories/AutoConfiguration.imports/
#   mapper XML/metadata json/yml）计入引用；容器注册注解类（@Component/@Service/... 宿主扫描锚
#   =容器注册类形态）按容器契约豁免（@Bean 注册类经名字引用面自然豁免）；E-82 跨模块 implements
#   经全库 wordset 引用面豁免；显式白名单=R4 点名形态 WebSearchFacade/TurnCancellationSweeper
#   （反射/SPI 注册面扫描盲区）+ Marker/Application/Bridge/package-info + AgenticTraceProperties
#   双轨（BL-audit1）。白名单外候选>0=闸门 FAIL（P0㉝ 终局五件套第五件）。
python - <<'PYEOF' || FAIL=1
import os, re, glob, sys
def norm(p): return p.replace(chr(92), '/')
main = [norm(p) for p in glob.glob('*/src/main/**/*.java', recursive=True)]
test = [norm(p) for p in glob.glob('*/src/test/**/*.java', recursive=True)]
res = [norm(p) for p in glob.glob('*/src/main/resources/**/*', recursive=True)]
res = [p for p in res if os.path.isfile(p) and (p.endswith(('.factories', '.imports', '.xml', '.json', '.yml', '.yaml', '.properties')) or '/META-INF/services/' in p)]
wordset = {}
for p in main + test:
    wordset[p] = set(re.findall(r'[A-Za-z_][A-Za-z0-9_]*', open(p, encoding='utf-8', errors='replace').read()))
res_text = '\n'.join(open(p, encoding='utf-8', errors='replace').read() for p in res)
REG = re.compile(r'@(Component|Service|Repository|Configuration|Controller|RestController|ControllerAdvice|FeignClient|Mapper|Entity|AutoConfiguration|ConfigurationProperties|SpringBootApplication)\b')
WHITELIST = {'WebSearchFacade', 'TurnCancellationSweeper', 'TravelStyle', 'TurnStateStore', 'CandidateFilterPort', 'QueryExpanderPort', 'ResultEnricherPort'}  # +TurnStateStore BU-8: SPI 端口（业务 MyBatis 适配器跨模块实现，与 Retriever 同族形态）  # +TravelStyle BN-audit1: output-contract typing anchor (zero-ref enum kept as contract documentation; contract-freeze priority)
cands = []
for p in main:
    name = p.split('/')[-1][:-5]
    if name.endswith(('Marker', 'Application')) or 'Bridge' in name or name == 'package-info' or name == 'AgenticTraceProperties':
        continue
    if name in WHITELIST:
        continue
    own = open(p, encoding='utf-8', errors='replace').read()
    if REG.search(own):
        continue
    refs_main = sum(1 for q in main if q != p and name in wordset[q])
    refs_test = sum(1 for q in test if name in wordset.get(q, set()))
    if refs_main == 0 and refs_test == 0 and name not in res_text:
        cands.append(p)
print('BM-6 dead-class dual-zero candidates (R4 hard-gate, whitelist-outside):', len(cands))
# BN-audit1: TravelStyle exempt (output-contract typing anchor, zero-ref enum kept as contract documentation; contract-freeze priority)
for c in cands:
    print('  CAND', c)
sys.exit(1 if cands else 0)
PYEOF
echo "BM-6 gate: dead-class dual-zero whitelist-outside=0 (R4 FAIL-gate; container-annotation + named-form whitelist)"

# ⑭ E-98 泛型定界守卫（BN-1 2026-10-12）：HedgeInFlightRegistry 界=<T extends RetrievedDoc>
#   且全库主代码 raw 注入=0（BL-5b 定界家族第四机器收口；豁免=import 行/注释行——
#   类名后随 `<` 或字母即参数化/子名，否则判 raw）。
grep -q "class HedgeInFlightRegistry<T extends RetrievedDoc>" \
  agentic-framework-rag/src/main/java/com/agentic/framework/rag/support/misc/HedgeInFlightRegistry.java \
  || { echo "E-98 violation: HedgeInFlightRegistry not bounded to RetrievedDoc"; FAIL=1; }
e98_raw=$(grep -rnE "HedgeInFlightRegistry[^<A-Za-z]" --include="*.java" agentic-framework-*/src/main travel-*/src/main 2>/dev/null \
  | grep -v ":import " | grep -vE ":[0-9]+: */?\*" | grep -vE ":[0-9]+: *//" | wc -l || true)
[ "$e98_raw" -eq 0 ] || { echo "E-98 raw-type injection violation: $e98_raw"; grep -rnE "HedgeInFlightRegistry[^<A-Za-z]" --include="*.java" agentic-framework-*/src/main travel-*/src/main 2>/dev/null | grep -v ":import " | grep -vE ":[0-9]+: *\*" | grep -vE ":[0-9]+: *//"; FAIL=1; }
echo "E-98 gate: HedgeInFlightRegistry bounded + raw-type injection in main=0 (BN-1)"

# ⑮ E-109 守卫（BT-1 2026-10-15）：框架 @ConfigurationProperties prefix 含 travel.=FAIL
#   （块/行注释剥离防误报——BS-1 判例 javadoc 文字计数陷阱；本批首例执法=BT-1 两处前缀终清；
#   覆盖 prefix= 命名形态，positional/value= 形态当轮全仓实锚=0 不在执法面）
python - <<'PYEOF' || FAIL=1
import glob, re, sys
bad = []
for p in sorted(glob.glob('agentic-framework-*/src/main/java/**/*.java', recursive=True)):
    txt = re.sub(r'/\*.*?\*/', '', open(p, encoding='utf-8', errors='replace').read(), flags=re.S)
    for i, l in enumerate(txt.splitlines(), 1):
        if l.strip().startswith('//'):
            continue
        if re.search(r'@ConfigurationProperties\s*\(\s*prefix\s*=\s*"travel\.', l):
            bad.append(f'{p}:{i}: {l.strip()[:100]}')
for b in bad:
    print('E-109 framework Properties travel-prefix violation:', b)
print(f"E-109 gate: framework @ConfigurationProperties travel.* prefix={len(bad)} (BT-1 FAIL-gate)")
sys.exit(1 if bad else 0)
PYEOF

# ⑯ E-110 守卫（BT-audit1 2026-10-16）：框架 main 代码业务子代理名=FAIL（块/行注释剥离防误报
#   ——WorkflowNode/SupervisorTraceSupport javadoc 示例不计数）。BT-2 清了 Properties 默认值，
#   但 RoutingChatClient 静态 CANONICAL_ORDER 仍持 4 业务名（闸门 A "全框架赋值形双查"漏网形态=
#   List.of 多行）——BT-audit1 终清后本守卫防回归；词表=4 子代理名（无歧义业务名词；
#   模型/城市名涉 SDK 类名与示例散文，维持抽验不入机械面）。
python - <<'PYEOF' || FAIL=1
import glob, re, sys
NAMES = ['preference_analysis', 'attraction_filter', 'route_arrangement', 'budget_estimation']
# BU-4 扩充（词域标签类）：仅字符串字面量形态匹配（标签泄漏本义）——planning 等作
# camelCase 标识符子串（如 planningExpansionEnabled 属性）属 BU-13② 邻域，不在本面
LABEL_WORDS = ['chat-domain', 'planning', 'knowledge']
bad = []
for p in sorted(glob.glob('agentic-framework-*/src/main/java/**/*.java', recursive=True)):
    txt = re.sub(r'/\*.*?\*/', '', open(p, encoding='utf-8', errors='replace').read(), flags=re.S)
    for i, l in enumerate(txt.splitlines(), 1):
        if l.strip().startswith('//'):
            continue
        for n in NAMES:
            if n in l:
                bad.append(f'{p}:{i}: [{n}] {l.strip()[:100]}')
        for w in LABEL_WORDS:
            q = chr(34) + chr(39)
            if re.search('[' + q + ']' + re.escape(w) + '[' + q + ']', l):
                bad.append(f'{p}:{i}: [label:{w}] {l.strip()[:100]}')
for b in bad:
    print('E-110 framework business-noun violation:', b)
print(f"E-110 gate: framework main-code business subagent names={len(bad)} (BT-audit1 FAIL-gate; comments stripped)")
sys.exit(1 if bad else 0)
PYEOF

# E-104 gate: framework public-signature bare Object outside 4-exemption + StreamEvent.data (BP series)
#   BT-1 2026-10-15 前移修复：BQ-4 加入时被置于 `exit "$FAIL"` 之后=死守卫从未执行（BQ~BS 闸门
#   "incl E-104" 报告失实，实测输出无 E-104 行）；+python3→python（Windows 无 python3 别名）
#   +subprocess 显式 utf-8 解码（cp936 默认解码 UTF-8 中文注释会 UnicodeDecodeError）。
python - <<'PYEOF' || FAIL=1
import subprocess, re, sys
exempt = {'AgenticLockAspect', 'JsonOps', 'ModelRouteInterceptor', 'DedupSubAgentHook',
          'ActionFingerprinter', 'StreamEvent', 'AgentTraceCollector',
          # +BT-1 首跑校准（守卫 BQ~BS 从未真执行，2026-10-15 首次实跑）：
          # toText(Object) 存根=SupervisorResponseRenderer 中性接口 ext-contract no-op（BM-3，与 4-ext-contract 豁免同类）
          'FrameworkWorkflowAutoConfiguration',
          # +CJ-gateB：RagQuery intentPayload 桥（CJ-E5a 方案明文授权 Object 载荷——宿主域意图
          # 挂载点，框架零解释零业务 import=R2 中立性裁定面；E-104 裸 Object 门的授权豁免，列审计复核）
          'RagQuery'}
violations = []
for line in subprocess.run(['grep','-rna','public.*Object ','agentic-framework-gateway/src/main',
    'agentic-framework-lock/src/main','agentic-framework-cache/src/main',
    'agentic-framework-stream/src/main','agentic-framework-rag/src/main','agentic-framework-etl/src/main',
    'agentic-framework-workflow/src/main','agentic-framework-memory/src/main','agentic-framework-trace/src/main',
    'agentic-framework-core/src/main','--include=*.java'], capture_output=True,
    encoding='utf-8', errors='replace').stdout.splitlines():
    f = line.split(':')[0].split('/')[-1][:-5]
    if f in exempt: continue
    if '/**' in line or ' *' in line or '//' in line: continue
    if 'boolean equals(Object' in line: continue  # +BT-1 首跑校准：equals(Object)=Java 协议强制签名，非 API 面 Object 泄漏
    if re.search(r'public\s+\w+(<[^>]+>)?\s+\w+\(.*Object\b', line):
        violations.append(line[:120])
print(f"E-104 gate: public bare-Object in framework signatures outside exemption={len(violations)} (BP; 4-ext-contract + util + AOP + StreamEvent.data exempt)")
for v in violations[:5]: print(f"  VIOLATION: {v}")
sys.exit(1 if violations else 0)
PYEOF

# ⑰ E-111 守卫（BU-1 2026-10-16）：模型错误语义三分——额度分类器方法体内禁限流状态码
#   字面量（R33 逻辑修正：不 grep 全文件——isRateLimited 的 429 状态级判定合法且必需；
#   守卫范围限定 isQuotaLike 方法体）。若额度分类重新纳入限流状态码则 FAIL（BT 批实弹
#   根因防回归：限流误判额度→40303 绊线杀轮）。注释剥离后检查（防 javadoc 历史注记误报）。
python - <<'PYEOF' || FAIL=1
import re, sys
p = 'travel-chat-domain/src/main/java/com/travel/domain/service/support/ModelQuotaExceptionSupport.java'
src = open(p, encoding='utf-8', errors='replace').read()
m = re.search(r'private\s+static\s+boolean\s+isQuotaLike\s*\(', src)
if not m:
    print('E-111 quota classifier isQuotaLike not found:', p); sys.exit(1)
i = src.index('{', m.end())
depth, j = 0, i
while j < len(src):
    if src[j] == '{': depth += 1
    elif src[j] == '}':
        depth -= 1
        if depth == 0: break
    j += 1
body = src[i:j+1]
body = re.sub(r'/\*.*?\*/', '', body, flags=re.S)
body = '\n'.join(l for l in body.splitlines() if not l.strip().startswith('//'))
violations = [] if '429' not in body else [l.strip()[:100] for l in body.splitlines() if '429' in l]
for v in violations: print('E-111 quota-classifier contains rate-limit status literal:', v)
print(f"E-111 gate: isQuotaLike method-body 429-literal check={len(violations)} (BU-1 FAIL-gate; comments stripped; isRateLimited exempt)")
sys.exit(1 if violations else 0)
PYEOF

# E-145（CF-D4）：业务 main 树 @Value agentic.* 读取白名单冻结（九文件，R3-3 复核嵌入）——
#   新增未登记=FAIL；agentic.namespace 读属白名单内正当面（文件级白名单覆盖）；
#   框架侧零变化。扫描面=八业务模块 src/main 显式路径（junction 复制面不入，repo 根递归判例）。
E145_ALLOW="GuardDomainConfig:SupervisorResultLedger:SupervisorRouteHandler:HydeQueryRewriter:LlmQueryExpander:ChatBreakpointStore:UserServiceImpl:AccessTokenBlacklistService:ReactiveJwtAuthFilter"
e145_violations=""
for m in travel-chat-domain travel-knowledge travel-memory travel-planning travel-stream-gateway travel-crawl travel-common; do
  while IFS= read -r f; do
    base=$(basename "$f" .java)
    case ":$E145_ALLOW:" in
      *":$base:"*) ;;  # 白名单在册
      *) e145_violations="$e145_violations$f"$'
' ;;
    esac
  done < <(grep -rlE '@Value\([^)]*agentic\.' "$m/src/main" --include="*.java" 2>/dev/null || true)
done
e145_n=$(printf '%s' "$e145_violations" | grep -c . || true)
[ "$e145_n" -eq 0 ] || { echo "E-145 business agentic.* @Value outside nine-file whitelist: $e145_n"; printf '%s
' "$e145_violations"; FAIL=1; }
echo "E-145 gate: business agentic.* @Value whitelist=9 frozen files, violations=$e145_n (CF-D4 FAIL-gate)"


# CK-C6（K-6 增量面）：属性默认值业务词扫描——仅锚定字段初始化行（禁扫 javadoc/注释行，
#   白名单豁免测试树）；锚定正则=private (String|List<String>) 字段初始化含业务词。
python - <<'PYEOF2' || FAIL=1
import glob, os, re, sys
pat = re.compile(r'^\s*private\s+(String|List<String>)\s+\w+\s*=\s*".*(?<![A-Za-z])(travel|attraction|itinerary|knowledge|-knowledge|city)(?![A-Za-z])', re.I)
LEGACY = {'AgenticRagProperties.java'}  # C6 门=增量门：BW-10⑪ 既有 cityAttrKey 豁免（禁追改存量）
violations = []
for f in glob.glob('agentic-framework-*/src/main/**/*.java', recursive=True):
    if '/target/' in f or os.path.basename(f) in LEGACY:
        continue
    for i, line in enumerate(open(f, encoding='utf-8', errors='replace'), 1):
        if pat.match(line):
            violations.append(f'{f}:{i}:{line.strip()[:90]}')
print(f"CK-C6 gate1: property-default business-word scan violations={len(violations)} (anchored lines; legacy exempt=1 BW-10⑪ file)")
for v in violations:
    print('  ', v)
sys.exit(1 if violations else 0)
PYEOF2

# CK-C6 门②：重复错误码扫描（ErrorCode values 无重复 code——反射面=源码正则提取）
python - <<'PYEOF2' || FAIL=1
import re, sys
src = open('travel-common/src/main/java/com/travel/common/exception/ErrorCode.java', encoding='utf-8').read()
codes = re.findall(r'\((\d{5})\s*,', src)
seen, dup = set(), []
for c in codes:
    if c in seen:
        dup.append(c)
    seen.add(c)
print(f"CK-C6 gate2: ErrorCode codes={len(codes)} duplicates={len(dup)} (B3 no-reuse discipline)")
if dup:
    print('  dup:', dup)
sys.exit(1 if dup else 0)
PYEOF2

if [ "$FAIL" -eq 0 ]; then
  echo "arch OK"
else
  echo "arch check FAILED"
fi
exit "$FAIL"
