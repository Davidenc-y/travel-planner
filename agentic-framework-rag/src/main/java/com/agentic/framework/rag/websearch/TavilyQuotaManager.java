package com.agentic.framework.rag.websearch;

import lombok.extern.slf4j.Slf4j;

// BW-10⑨：@Value 已迁 AgenticRagProperties（键不变，默认=原现值；BG-5 过渡期双读披露随迁作废）。
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;

/**
 * J-2c：Tavily 月度积分管控（三层递进：硬限/预警/降级）。
 *
 * <p>Redis 计数器 {@code travel:tavily:credits:{yyyy-MM}}，TTL 至月末自动重置。
 * 三层阈值（默认 1000/800/500）：</p>
 * <ul>
 *   <li><b>exhausted</b>（≥1000）：完全停止搜索，返回 empty 静默降级</li>
 *   <li><b>degraded_warn</b>（≥800）：暂停 description 批量补全，保留 openHours/ticketPrice</li>
 *   <li><b>degraded_soft</b>（≥500）：降级处理（阈值语义定义在业务消费侧，框架面不持业务评分规则；BW-13b⑦ 文案中性化）</li>
 *   <li><b>normal</b>（&lt;500）：正常运行</li>
 * </ul>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
public class TavilyQuotaManager {

    /** Redis 计数键前缀（BK-2b R4 配置化；BM-1a E-100 收口：缺省经 ns 拼接，ns=travel 时逐字节等价旧值 travel:tavily:credits:——计数器零分裂零重置）。 */
    private final String keyPrefix;

    private final StringRedisTemplate redis;
    private final int monthlyCreditLimit;
    private final int monthlyWarnThreshold;
    private final int monthlyDegradeThreshold;
    private final String quotaMode;

    /**
     * v2.0.7.28（2026-09-29）：阈值由字段 @Value 改构造器注入——Spring 装配语义不变
     * （三键默认值逐字保留），纯单测可直接构造（原字段注入在无 Spring 上下文时默认 0=
     * 阈值失效不可测；ReflectionTestUtils 为项目反模式禁令）。
     *
     * <p>AS-1（v2.0.7.36 候选）：增第 4 键 quota-mode——{@code strict}=现状硬停（默认，
     * E-33 字节等价）；{@code advisory}=仅告警不硬停（canSearch 恒 true，Redis 计数与
     * 阈值 WARN 保留，硬停依赖 Tavily API 自身 429/432）。与 LLMBudgetGuard（LLM token
     * 预算面）完全独立，fail-open 语义各自独立无交互。</p>
     */
    /** BW-10⑨：Spring 装配入口（@Value 迁 AgenticRagProperties；键不变）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public TavilyQuotaManager(StringRedisTemplate redis, org.springframework.core.env.Environment environment,
                              com.agentic.framework.rag.config.AgenticRagProperties properties) {
        // BW-audit1：environment 透传（前缀空白时 ns 派生——原 null 直传=boot-only NPE）
        this(redis, environment, properties.getTavily().getCreditsKeyPrefix(),
                properties.getWebSearch().getMonthlyCreditLimit(),
                properties.getWebSearch().getMonthlyWarnThreshold(),
                properties.getWebSearch().getMonthlyDegradeThreshold(),
                properties.getWebSearch().getQuotaMode());
    }

    /** 测试/直构保留面（显式全参；environment 供 keyPrefix 空缺时 ns 派生）。 */
    public TavilyQuotaManager(StringRedisTemplate redis,
                              org.springframework.core.env.Environment environment,
                              String keyPrefix,
                              int monthlyCreditLimit,
                              int monthlyWarnThreshold,
                              int monthlyDegradeThreshold,
                              String quotaMode) {
        this.redis = redis;
        this.keyPrefix = keyPrefix == null || keyPrefix.isBlank()
                ? com.agentic.framework.core.AgenticNamespace.resolve(environment) + ":tavily:credits:"
                : keyPrefix;
        this.monthlyCreditLimit = monthlyCreditLimit;
        this.monthlyWarnThreshold = monthlyWarnThreshold;
        this.monthlyDegradeThreshold = monthlyDegradeThreshold;
        this.quotaMode = quotaMode;
    }

    private String currentMonthKey() {
        return keyPrefix + YearMonth.now();
    }

    /**
     * 剩余额度是否足够（搜索调用前检查）。
     * v2.0.7.28：Redis 不可达时 fail-open 放行+WARN——配额器是计费护栏非业务闸，
     * Redis 故障不应阻断 web-search 主链（超时/降级链已在适配器层兜底）。
     * AS-1：advisory 模式直通恒 true（仅告警不硬停，硬停依赖 Tavily API 自身 429/432）；
     * 非 advisory 一切值（含 null/笔误）落 strict=安全默认；strict 分支行为逐字未动。
     */
    public boolean canSearch() {
        if ("advisory".equals(quotaMode)) {
            return true;
        }
        try {
            String used = redis.opsForValue().get(currentMonthKey());
            int usedCount = used == null ? 0 : Integer.parseInt(used);
            return usedCount < monthlyCreditLimit;
        } catch (Exception e) {
            log.warn("[TavilyQuota] canSearch Redis 不可达，fail-open 放行（BW-5⑦ 补全栈）", e);
            return true;
        }
    }

    /**
     * 2026-09-30 审计修复：外部证据表明额度已耗尽（如 API 432）——把计数补推到硬限。
     * 场景：SNI 选择性阻断期间失败调用未计数，Redis 读数低于实际消耗；432 是 API 侧
     * 权威口径，补推后 canSearch()/currentMode() 立即 exhausted，后续零外发零浪费。
     */
    public void markExternallyExhausted() {
        // v2.0.7.28 修正（2026-09-29）：v2.0.7.27 首版用 increment(limit)=叠加超推
        // （832+1000=1832 且重复 432 持续膨胀）——改为"不低于硬限"幂等语义：
        // 仅当当前读数低于硬限时才 SET 至硬限，重复调用零副作用。
        try {
            String key = currentMonthKey();
            String used = redis.opsForValue().get(key);
            int current = used == null ? 0 : Integer.parseInt(used);
            if (current < monthlyCreditLimit) {
                redis.opsForValue().set(key, String.valueOf(monthlyCreditLimit), Duration.between(
                        LocalDateTime.now(), YearMonth.now().atEndOfMonth().atTime(23, 59, 59)));
            }
            log.warn("[TavilyQuota] 外部证据(432)标记 exhausted: 计数 {} -> 硬限 {}（幂等 SET）",
                    current, monthlyCreditLimit);
        } catch (Exception e) {
            // Redis 不可达：记账失败不阻断降级链（canSearch 的 fail-open 已保证后续口径）
            log.warn("[TavilyQuota] markExternallyExhausted 记账失败（Redis 不可达，降级链继续）（BW-5⑦ 补全栈）", e);
        }
    }

    /** 消耗 1 credit（搜索成功后调用；v2.0.7.28：Redis 不可达吞异常 WARN——计费丢失不阻断业务） */
    public void consume() {
        try {
            String key = currentMonthKey();
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1) {
                // 首次使用，设置 TTL 至月末
                redis.expire(key, Duration.between(
                        LocalDateTime.now(),
                        YearMonth.now().atEndOfMonth().atTime(23, 59, 59)));
            }
            if (count != null) {
                checkThresholds(count.intValue());
            }
        } catch (Exception e) {
            log.warn("[TavilyQuota] consume 计数失败（Redis 不可达，本次消耗未记账）: {}", e.getMessage());
        }
    }

    private void checkThresholds(int used) {
        if (used == monthlyDegradeThreshold) {
            log.warn("[TavilyQuota] 月度降级线: 已用 {}/{} credits, 降级策略C生效（策略语义见业务消费侧）",
                    used, monthlyCreditLimit);
        }
        if (used == monthlyWarnThreshold) {
            log.warn("[TavilyQuota] 月度预警线: 已用 {}/{} credits, 降级策略A生效: 暂停description批量补全",
                    used, monthlyCreditLimit);
        }
        if (used >= monthlyCreditLimit) {
            log.warn("[TavilyQuota] 月度配额耗尽: 已用 {}/{} credits, 后续搜索静默降级直至月初重置",
                    used, monthlyCreditLimit);
        }
    }

    /** 当前管控模式 */
    public String currentMode() {
        int used = getUsedCount();
        if (used >= monthlyCreditLimit) return "exhausted";
        if (used >= monthlyWarnThreshold) return "degraded_warn";
        if (used >= monthlyDegradeThreshold) return "degraded_soft";
        return "normal";
    }

    /** 剩余 credits */
    public int remaining() {
        return Math.max(0, monthlyCreditLimit - getUsedCount());
    }

    private int getUsedCount() {
        try {
            String used = redis.opsForValue().get(currentMonthKey());
            return used == null ? 0 : Integer.parseInt(used);
        } catch (Exception e) {
            log.warn("[TavilyQuota] getUsedCount Redis 不可达按 0 读（观测面）: {}", e.getMessage());
            return 0;
        }
    }
}
