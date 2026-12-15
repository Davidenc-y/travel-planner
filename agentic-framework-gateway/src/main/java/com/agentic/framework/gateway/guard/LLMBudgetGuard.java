package com.agentic.framework.gateway.guard;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.agentic.framework.core.AgenticNamespace;
import com.agentic.framework.gateway.config.AgenticGatewayModelProperties;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * E-55（2026-09-29 立规）：LLM token 预算硬闸——跨会话/跨调用方的**代码级**强制层。
 *
 * <p>背景：AG 审计实弹窗一小时 382 万 tokens（时长模式梯度压测无轮数上限）致 DashScope
 * 账户欠费；文档型纪律（E-55 规程）换会话/换模型即失效——本类为机制化兜底：无论调用方
 * 是 k6/curl/浏览器/未来脚本，只要走 {@link com.agentic.framework.gateway.route.RoleRoutingChatModel}（chatModel/lightModel
 * 唯一喉道），超预算即拒绝。</p>
 *
 * <p><b>机制</b>：进程内滑动计数（小时+日双层，同 TavilyQuotaManager 语义分层）；调用前查
 * 预算（超限抛 {@link LLMBudgetExceededException}，语义=NonTransient 类由既有降级链消化：
 * chat 主链走 error 帧/直答流 403 包装路径），调用后按 usage 累计。进程内计数=单实例口径
 * （多实例部署时每实例各限，保守方向安全）。</p>
 *
 * <p><b>配置</b>（宿主侧预算绑定键）：enabled 默认 <b>true</b>（用户 2026-09-29 授权的
 * 保护性行为变更——事故后立规）；daily-tokens 默认 3,000,000（≈生产日聊天百轮量级）；
 * hourly-tokens 默认 600,000（防小时级失控烧穿——382 万/时事故将被截断在 60 万）。
 * 关闭或调高仅经 Nacos 显式配置，禁止代码改默认值。</p>
 *
 * <p>覆盖面声明：chat 调用（主模型+lightModel 经 RoleRouting 喉道）全覆盖；DashScope
 * rerank/embedding 直连不在本闸（量级小一个数量级，QU/hyde 冷路径另有 llmoff 四键形态）。</p>
 *
 * <p>AK-3b（观测面）：进程内 check/reject 计数（AtomicLong 零依赖形态——
 * agentic-framework-gateway pom 无 actuator/micrometer 依赖，MeterRegistry 不可编译=withEf
 * 同族 API 存在性陷阱，二审实证禁引用）；getter 供测试/观测，拒绝时 INFO 摘要行
 * 供审计窗日志取证。跨实例共享口径的权威观测仍是 Redis 键 {ns}:ai:budget:* 本身
 * （AR-3），本地计数仅进程内辅助。</p>
 */
@Slf4j
public final class LLMBudgetGuard {

    /** 预算超限异常（语义对齐 NonTransient：重试无意义，调用方走降级） */
    public static final class LLMBudgetExceededException extends RuntimeException {
        public LLMBudgetExceededException(String message) {
            super(message);
        }
    }

    private final boolean enabled;
    private final long dailyTokens;
    private final long hourlyTokens;
    /** CL-A2：逐调用读源（非 null=热更面，限值/开关每次调用现读；null=旧构造拷贝语义）。 */
    private final Supplier<AgenticGatewayModelProperties.Budget> budgetSource;
    /** AI-3a：Redis 共享口径开关（默认 false=E-33 进程内现状零变化；true=多实例共享计数，AK 批开启） */
    private final boolean redisEnabled;
    private final ObjectProvider<StringRedisTemplate> redisProvider;

    /** AR-3：Redis 键（日/时滚动窗，TTL 自清理） */
    private final String dayKeyPrefix;
    private final String hourKeyPrefix;
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter HOUR_FMT = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final Duration DAY_KEY_TTL = Duration.ofHours(26);
    private static final Duration HOUR_KEY_TTL = Duration.ofHours(2);

    private volatile String dayKey = "";
    private volatile String hourKey = "";
    private final AtomicLong dayUsed = new AtomicLong();
    private final AtomicLong hourUsed = new AtomicLong();
    /** AK-3b：进程内观测计数（检查次数/拒绝次数；仅 enabled 态统计） */
    private final AtomicLong checkCount = new AtomicLong();
    private final AtomicLong rejectCount = new AtomicLong();

    // CX-B4（B-2）：分账面——估值 tokens/次数与取消终止（Redis 键 {prefix}d:{date}:est/estn/cxl 与 h: 同构；
    // 主账本与既有键不变；进程内降级面同构 AtomicLong）
    private final AtomicLong estTokensDay = new AtomicLong();
    private final AtomicLong estTokensHour = new AtomicLong();
    private final AtomicLong estCallsDay = new AtomicLong();
    private final AtomicLong estCallsHour = new AtomicLong();
    private final AtomicLong cxlCallsDay = new AtomicLong();
    private final AtomicLong cxlCallsHour = new AtomicLong();

    /** E-55 既有三参构造（既有单测/装配零破坏）：委托五参=Redis 层关闭。 */
    public LLMBudgetGuard(boolean enabled, long dailyTokens, long hourlyTokens) {
        this(enabled, dailyTokens, hourlyTokens, false, null, AgenticNamespace.APP_FALLBACK);
    }

    /** AI-3a：完整构造（ObjectProvider 可选注入——无 Redis bean 时 getIfAvailable()=null，GrayReleaseManager 同款先例）。 */
    public LLMBudgetGuard(boolean enabled, long dailyTokens, long hourlyTokens,
                          boolean redisEnabled, ObjectProvider<StringRedisTemplate> redisProvider) {
        this(enabled, dailyTokens, hourlyTokens, redisEnabled, redisProvider,
                AgenticNamespace.APP_FALLBACK);
    }

    /** BV-9: namespace-aware constructor used by gateway assembly. */
    public LLMBudgetGuard(boolean enabled, long dailyTokens, long hourlyTokens,
                          boolean redisEnabled, ObjectProvider<StringRedisTemplate> redisProvider,
                          String namespace) {
        this.enabled = enabled;
        this.dailyTokens = Math.max(0, dailyTokens);
        this.hourlyTokens = Math.max(0, hourlyTokens);
        this.redisEnabled = redisEnabled;
        this.redisProvider = redisProvider;
        this.budgetSource = null;
        String prefix = AgenticNamespace.of(namespace).prefix() + "ai:budget:";
        this.dayKeyPrefix = prefix + "d:";
        this.hourKeyPrefix = prefix + "h:";
    }

    /**
     * CL-A2：逐调用读构造（Nacos rebind 热更面）——开关/日/时限值经 budgetSource
     * 每次调用现读（对齐 ChatBudgetPresets 逐调用读先例 AbstractSupervisorExecutor:53）。
     *
     * <p>可见性=最终一致（Properties rebind 反射改字段无 volatile，预算限值非强一致语义）；
     * E2E-1 语义注记：Redis 日/时键=固定窗 TTL 自清理，限值热更不追溯已计数窗口。</p>
     */
    public LLMBudgetGuard(Supplier<AgenticGatewayModelProperties.Budget> budgetSource,
                          boolean redisEnabled, ObjectProvider<StringRedisTemplate> redisProvider,
                          String namespace) {
        this.enabled = false;
        this.dailyTokens = 0;
        this.hourlyTokens = 0;
        this.redisEnabled = redisEnabled;
        this.redisProvider = redisProvider;
        this.budgetSource = budgetSource;
        String prefix = AgenticNamespace.of(namespace).prefix() + "ai:budget:";
        this.dayKeyPrefix = prefix + "d:";
        this.hourKeyPrefix = prefix + "h:";
    }

    /** CL-A2：开关逐调用读（budgetSource 非 null=现读；null=旧拷贝）。 */
    private boolean budgetEnabled() {
        return budgetSource != null ? budgetSource.get().isEnabled() : enabled;
    }

    /** CL-A2：日限额逐调用读（clamp 语义同构造期 Math.max(0,x)）。 */
    private long dailyTokens() {
        return budgetSource != null ? Math.max(0, budgetSource.get().getDailyTokens()) : dailyTokens;
    }

    /** CL-A2：时限额逐调用读。 */
    private long hourlyTokens() {
        return budgetSource != null ? Math.max(0, budgetSource.get().getHourlyTokens()) : hourlyTokens;
    }

    /** 调用前预算检查（超限抛 LLMBudgetExceededException；关=直通；Redis 开=共享口径读数，异常降级进程内；CL-A2=限值逐调用读） */
    public void checkBeforeCall() {
        if (!budgetEnabled()) {
            return;
        }
        // CV-H1③：限值 0=未配置 → fail-fast（业务默认 600k/3M 已退役；yml 显式值承载）
        if (dailyTokens() <= 0 || hourlyTokens() <= 0) {
            throw new IllegalStateException(
                    "LLM budget limit 未配置（daily/hourly=0；CV-H1③ 业务默认值退役——业务 yml 须显式限值）");
        }
        checkCount.incrementAndGet();
        rollIfNeeded();
        if (redisEnabled) {
            long[] used = redisGetUsed();
            if (used != null) {
                if (used[0] >= dailyTokens()) {
                    throw reject("LLM daily token budget exceeded (redis): used=" + used[0] + " limit=" + dailyTokens()
                            + " (daily budget; E-55/AR-3)");
                }
                if (used[1] >= hourlyTokens()) {
                    throw reject("LLM hourly token budget exceeded (redis): used=" + used[1] + " limit=" + hourlyTokens()
                            + " (hourly budget; E-55/AR-3)");
                }
                return;
            }
            // Redis 不可用/异常=降级进程内（现状逻辑为 fallback 层），继续走进程内口径
        }
        long d = dayUsed.get();
        long h = hourUsed.get();
        if (d >= dailyTokens()) {
            throw reject("LLM daily token budget exceeded: used=" + d + " limit=" + dailyTokens()
                    + " (daily budget; E-55)");
        }
        if (h >= hourlyTokens()) {
            throw reject("LLM hourly token budget exceeded: used=" + h + " limit=" + hourlyTokens()
                    + " (hourly budget; E-55)");
        }
    }

    /** AK-3b：拒绝统一出口（计数+INFO 摘要行供审计窗日志取证；异常语义零变化）。 */
    private LLMBudgetExceededException reject(String message) {
        long rejects = rejectCount.incrementAndGet();
        log.info("[LLMBudget] 拒绝摘要（进程内观测）: checks={} rejects={}", checkCount.get(), rejects);
        return new LLMBudgetExceededException(message);
    }

    /** 调用后按 usage 累计（usage 缺失/异常时按保守估值 4,000 计；Redis 开=INCRBY 共享记账，异常降级进程内；CL-A2=开关逐调用读） */
    /** CY-D7 op3：无 usage 调用的保守估值（budgetSource 逐调用读；缺省/缺载体=4000 旧行为） */
    private long estimateTokensPerCall() {
        AgenticGatewayModelProperties.Budget b = budgetSource == null ? null : budgetSource.get();
        return b == null ? 4_000L : b.getEstimateTokensPerNoUsageCall();
    }

    public void recordAfterCall(Long usageTokens) {
        if (!budgetEnabled()) {
            return;
        }
        rollIfNeeded();
        long add = usageTokens != null && usageTokens > 0 ? usageTokens : estimateTokensPerCall();
        if (redisEnabled && redisRecord(add)) {
            return;
        }
        dayUsed.addAndGet(add);
        hourUsed.addAndGet(add);
        if (log.isDebugEnabled() && (dayUsed.get() % 100_000) < add) {
            log.debug("[LLMBudget] day={}/{} hour={}/{}", dayUsed.get(), dailyTokens(), hourUsed.get(), hourlyTokens());
        }
    }

    /** CX-B4（B-2）：分账重载——usage 缺失/异常=主账本仍保守 4,000（不变）且估值面 est+=4,000、estn+=1；
     *  cancelled=取消终止面 cxl+=1。Redis 开=既有 Lua 同形分键记账（独立键，主账本不动），异常降级进程内。 */
    public void recordAfterCall(Long usageTokens, boolean cancelled) {
        recordAfterCall(usageTokens);
        if (!budgetEnabled()) {
            return;
        }
        boolean estimated = usageTokens == null || usageTokens <= 0;
        String dayStamp = LocalDate.now().format(DAY_FMT);
        String hourStamp = LocalDateTime.now().format(HOUR_FMT);
        if (estimated) {
            long estimate = estimateTokensPerCall();
            if (!(redisEnabled && redisRecord(estimate,
                    dayKeyPrefix + dayStamp + ":est", hourKeyPrefix + hourStamp + ":est"))) {
                estTokensDay.addAndGet(estimate);
                estTokensHour.addAndGet(estimate);
            }
            if (!(redisEnabled && redisRecord(1L,
                    dayKeyPrefix + dayStamp + ":estn", hourKeyPrefix + hourStamp + ":estn"))) {
                estCallsDay.incrementAndGet();
                estCallsHour.incrementAndGet();
            }
        }
        if (cancelled) {
            if (!(redisEnabled && redisRecord(1L,
                    dayKeyPrefix + dayStamp + ":cxl", hourKeyPrefix + hourStamp + ":cxl"))) {
                cxlCallsDay.incrementAndGet();
                cxlCallsHour.incrementAndGet();
            }
        }
    }

    /** CX-B4：分账只读面（进程内降级态观测；Redis 态经 /budget 直读键）。 */
    public long estimatedTokensDay() { return estTokensDay.get(); }
    public long estimatedCallsDay() { return estCallsDay.get(); }
    public long cancelledCallsDay() { return cxlCallsDay.get(); }

    /** 到达新时段时清零（无锁双检：旧值读偏仅造成保守方向误差） */
    private void rollIfNeeded() {
        LocalDate today = LocalDate.now();
        String dk = today.toString();
        if (!dk.equals(dayKey)) {
            synchronized (this) {
                if (!dk.equals(dayKey)) {
                    dayKey = dk;
                    dayUsed.set(0);
                    // CX-B4：分账计数随日窗同步滚动（三键同 TTL 自清理，进程内面同构）
                    estTokensDay.set(0);
                    estCallsDay.set(0);
                    cxlCallsDay.set(0);
                }
            }
        }
        String hk = LocalDateTime.now().toString().substring(0, 13);
        if (!hk.equals(hourKey)) {
            synchronized (this) {
                if (!hk.equals(hourKey)) {
                    hourKey = hk;
                    hourUsed.set(0);
                    estTokensHour.set(0);
                    estCallsHour.set(0);
                    cxlCallsHour.set(0);
                }
            }
        }
    }

    /** AR-3：Redis 读数（[日 used, 时 used]）；null=Redis 不可用/异常（调用方降级进程内）。 */
    private long[] redisGetUsed() {
        StringRedisTemplate redis = redisTemplate();
        if (redis == null) {
            return null;
        }
        try {
            String dv = redis.opsForValue().get(dayKeyPrefix + LocalDate.now().format(DAY_FMT));
            String hv = redis.opsForValue().get(hourKeyPrefix + LocalDateTime.now().format(HOUR_FMT));
            return new long[]{dv == null ? 0 : Long.parseLong(dv), hv == null ? 0 : Long.parseLong(hv)};
        } catch (Exception e) {
            log.warn("[LLMBudget] Redis 读数异常降级进程内: {}", e.getMessage());
            return null;
        }
    }

    /** BW-6②：预算记账单 Lua——INCRBY+首次 PEXPIRE 原子化（原 INCRBY 与 expire 两步非原子，
     *  崩溃窗口内产生无 TTL 键=日/时桶永不过期累积）。 */
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> BUDGET_SCRIPT =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                    "local d = redis.call('INCRBY', KEYS[1], ARGV[1]) "
                            + "if d == tonumber(ARGV[1]) then redis.call('PEXPIRE', KEYS[1], ARGV[2]) end "
                            + "local h = redis.call('INCRBY', KEYS[2], ARGV[3]) "
                            + "if h == tonumber(ARGV[3]) then redis.call('PEXPIRE', KEYS[2], ARGV[4]) end "
                            + "return 1", Long.class);

    /** AR-3：INCRBY 两键（首次设 TTL：日 26h/时 2h=滚动窗自清理）；false=Redis 不可用/异常（已降级进程内）。 */
    private boolean redisRecord(long add) {
        return redisRecord(add, dayKeyPrefix + LocalDate.now().format(DAY_FMT),
                hourKeyPrefix + LocalDateTime.now().format(HOUR_FMT));
    }

    /** CX-B4：分账同形重载（任意日/时键对；同一 Lua 形态=INCRBY+首次 PEXPIRE）。 */
    private boolean redisRecord(long add, String dayKey, String hourKey) {
        StringRedisTemplate redis = redisTemplate();
        if (redis == null) {
            return false;
        }
        try {
            redis.execute(BUDGET_SCRIPT, java.util.List.of(dayKey, hourKey),
                    String.valueOf(add), String.valueOf(DAY_KEY_TTL.toMillis()),
                    String.valueOf(add), String.valueOf(HOUR_KEY_TTL.toMillis()));
            return true;
        } catch (Exception e) {
            log.warn("[LLMBudget] Redis 记账异常降级进程内: {}", e.getMessage());
            return false;
        }
    }

    /** GrayReleaseManager 同款：无 Redis bean 时 getIfAvailable()=null。 */
    private StringRedisTemplate redisTemplate() {
        return redisProvider == null ? null : redisProvider.getIfAvailable();
    }

    /** 只读快照（可观测/测试用） */
    public long dayUsed() {
        rollIfNeeded();
        return dayUsed.get();
    }

    public long hourUsed() {
        rollIfNeeded();
        return hourUsed.get();
    }

    public boolean enabled() {
        return budgetEnabled();
    }

    /** AK-3b：进程内检查次数（仅 enabled 态统计；多实例各自计数，共享口径看 Redis 键）。 */
    public long checkCount() {
        return checkCount.get();
    }

    /** AK-3b：进程内拒绝次数。 */
    public long rejectCount() {
        return rejectCount.get();
    }
}
