package com.travel.domain.service.quota;

import com.travel.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * CS-C1：用户级轮次配额（小时/日双窗）。
 *
 * <p>键：{@code {ns}:ai:budget:u:{userId}:h:{yyyyMMddHH}} / {@code :d:{yyyyMMdd}}（TTL 2h/26h，
 * 与全局 LLMBudgetGuard 键形同族）。检查=轮次入口（StreamPreparer，userId 显式在链=零
 * ThreadLocal 跨线程面）；记账=轮次终态按 aiTokens（粗粒度近似：中断轮不计量，全局
 * guard 仍为调用级真闸）。超限抛 40309 USAGE_LIMIT_EXCEEDED（修订⑦：新码 429——40303=MODEL_QUOTA_EXCEEDED(402,"请充值")语义错配禁复用；前端 C3 增对应 handled 分支）。</p>
 *
 * <p>E-7：travel.ai.budget.user.enabled=false 一键回退（不检查不记账；snapshot 返回
 * enabled=false 供前端隐藏配额条）。Redis 异常=检查放行+记账跳过（fail-open）。</p>
 */
@Slf4j
@Component
public class UserQuotaService {

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final StringRedisTemplate redis;
    private final String keyPrefix; // {ns}:ai:budget:u:（初始化=AgenticNamespace 同款 prefix 形态）
    private final boolean enabled;
    private final long hourlyTokens;
    private final long dailyTokens;

    /** 修订⑫a（B4 判例：@Value 构造参数位）——测试开关矩阵可 new 直构注值零反射。
     *  bean 路径 keyPrefix 由装配侧传 {ns} 解析值（AgenticNamespace 同款形态）。 */
    /** CS-audit1（boot 致命修复）：keyPrefix 由 @Value namespace 派生（A1a SessionTurnGateStore 同款）——
     * 原骨架裸 String keyPrefix 参数=Spring 注入 String bean 失败→planning 启动即死（审计 boot 实弹抓出）。 */
    public UserQuotaService(StringRedisTemplate redis,
            @Value("${agentic.namespace}") String namespace,
            @Value("${travel.ai.budget.user.enabled:true}") boolean enabled,
            @Value("${travel.ai.budget.user.hourly-tokens:600000}") long hourlyTokens,
            @Value("${travel.ai.budget.user.daily-tokens:3000000}") long dailyTokens) {
        this.redis = redis;
        this.keyPrefix = com.agentic.framework.core.AgenticNamespace.of(namespace).prefix() + "ai:budget:u:";
        this.enabled = enabled;
        this.hourlyTokens = hourlyTokens;
        this.dailyTokens = dailyTokens;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    private boolean isEnabledLive() {
        if (environment != null) {
            String v = environment.getProperty("travel.ai.budget.user.enabled");
            if (v != null && !v.isBlank()) {
                return Boolean.parseBoolean(v.trim());
            }
        }
        return enabled;
    }

    /** 轮次入口检查；超限抛 ErrorCode.USAGE_LIMIT_EXCEEDED(40309)（粗粒度文案，无数字细节）。 */
    public void checkQuota(long userId) {
        if (!isEnabledLive()) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            if (read(key(userId, "h", now)) >= hourlyTokens || read(key(userId, "d", now)) >= dailyTokens) {
                throw new BusinessException(com.travel.common.exception.ErrorCode.USAGE_LIMIT_EXCEEDED.code(),
                        "当前用户本时段 token 用量已达上限，请稍后再试");
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.warn("[UserQuota] check fail-open: userId={}", userId, e);
        }
    }

    /** 轮次终态记账（best-effort，永不影响主流程；CW 审计修复：统一走 isEnabledLive 热开关）。 */
    public void recordUsage(long userId, long tokens) {
        if (!isEnabledLive() || tokens <= 0) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            String hk = key(userId, "h", now), dk = key(userId, "d", now);
            redis.opsForValue().increment(hk, tokens);
            redis.opsForValue().increment(dk, tokens);
            redis.expire(hk, Duration.ofHours(2));
            redis.expire(dk, Duration.ofHours(26));
        } catch (Exception e) {
            log.warn("[UserQuota] record skipped: userId={}, tokens={}", userId, tokens);
        }
    }

    /** 配额快照（/me/usage-quota 端点载体；CW 审计修复：统一走 isEnabledLive 热开关）。 */
    public QuotaSnapshot snapshot(long userId) {
        LocalDateTime now = LocalDateTime.now();
        return new QuotaSnapshot(isEnabledLive(), hourlyTokens, readSafe(key(userId, "h", now)),
                dailyTokens, readSafe(key(userId, "d", now)));
    }

    public record QuotaSnapshot(boolean enabled, long hourlyLimit, long hourlyUsed,
                                long dailyLimit, long dailyUsed) {
    }

    private String key(long userId, String win, LocalDateTime now) {
        return keyPrefix + userId + ":" + win + ":" + (win.equals("h") ? HOUR.format(now) : DAY.format(now));
    }

    private long read(String key) {
        String v = redis.opsForValue().get(key);
        return v == null ? 0L : Long.parseLong(v);
    }

    private long readSafe(String key) {
        try {
            return read(key);
        } catch (Exception e) {
            return 0L;
        }
    }
}
