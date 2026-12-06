package com.travel.planning.util.auth;

import com.agentic.framework.core.AgenticNamespace;
import com.agentic.framework.core.guard.RateLimiter;
import com.travel.common.util.LogHash;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;

/** CX-A3（S-5）：登录专用节流——① 每 IP 滑窗（框架 RateLimiter）；② (用户名, IP) 失败计数 + 指数退避（Redis）。
 *  用户名维度的硬锁定保留为可选回退（login-lock-scope=username）。
 *
 * <p>审计修正（2026-12-06）：</p>
 * <ul>
 *  <li>计数存活期与锁定时长解耦——原计数自首次失败起算、存活期=基础锁定时长，而锁定期内不再计数，
 *      锁到期时计数已先一步清零，退避阶梯（15→30→60→120）永远停在第一级；现计数存活期取
 *      max(观察窗, 本次锁定时长)，锁到期后的下一次失败接着上一级升级。</li>
 *  <li>键里的用户名改取摘要——登录体无长度校验且入口未鉴权，原文进键则键长无上界；
 *      {@link #keyId} 归一（trim+小写）后取 SHA-256，固定 64 hex，大小写变体共用同一计数器。</li>
 *  <li>{@code login-lock-scope} 非法值启动即失败——原实现非 username_ip 一律静默落到按用户名硬锁定
 *      （可被用来锁号），配置手误不应改变防护形态。</li>
 * </ul> */
@Component
public class LoginThrottle {

    /** login-lock-scope 合法值：username_ip=配对退避（默认）；username=按用户名硬锁定（回退值）。 */
    public static final String SCOPE_USERNAME_IP = "username_ip";
    public static final String SCOPE_USERNAME = "username";

    /** 失败计数观察窗缺省（分钟）。须大于基础锁定时长，否则计数与锁同期到期、退避不升级。 */
    public static final int DEFAULT_FAIL_WINDOW_MINUTES = 1440;

    private final StringRedisTemplate redis;
    private final String nsPrefix;
    private final int ipPerMinute;
    private final int registerPerMinute;
    private volatile RateLimiter ipLimiter;
    private volatile RateLimiter registerLimiter;

    public LoginThrottle(StringRedisTemplate redis,
                         AgenticNamespace ns,
                         @Value("${travel.auth.login-ip-per-minute:20}") int ipPerMinute,
                         @Value("${travel.auth.register-ip-per-minute:10}") int registerPerMinute) {
        this.redis = redis;
        this.nsPrefix = ns.prefix();
        this.ipPerMinute = ipPerMinute;
        this.registerPerMinute = registerPerMinute;
    }

    /** 每 IP 滑窗准入；false=节流。 */
    public boolean allowIp(String ip) {
        if (ipPerMinute <= 0 || ip == null || ip.isBlank()) return true;
        RateLimiter g = ipLimiter;
        if (g == null) { synchronized (this) { if (ipLimiter == null) ipLimiter = new RateLimiter(ipPerMinute); g = ipLimiter; } }
        return g.tryAcquire("login:ip:" + ip);
    }

    /** 注册端点每 IP 滑窗准入（独立桶，键前缀 login:reg:ip:）；false=节流。 */
    public boolean allowRegisterIp(String ip) {
        if (registerPerMinute <= 0 || ip == null || ip.isBlank()) return true;
        RateLimiter g = registerLimiter;
        if (g == null) { synchronized (this) { if (registerLimiter == null) registerLimiter = new RateLimiter(registerPerMinute); g = registerLimiter; } }
        return g.tryAcquire("login:reg:ip:" + ip);
    }

    /** 键用用户名摘要：trim+小写归一后取 SHA-256（固定 64 hex）。登录入口未鉴权且原无长度上界——
     *  原文进键则键长无界；大小写变体归一到同一计数器。登录相关的全部 Redis 键共用本派生。 */
    public static String keyId(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        String id = LogHash.sha256Hex(normalized);
        if (id == null) {
            throw new IllegalStateException("SHA-256 unavailable: cannot derive login lock key");
        }
        return id;
    }

    /** login-lock-scope 取值校验（宿主启动期调用）：非法值抛异常——不再静默回退到按用户名硬锁定。 */
    public static String requireValidLockScope(String scope) {
        String normalized = scope == null ? "" : scope.trim();
        if (!SCOPE_USERNAME_IP.equals(normalized) && !SCOPE_USERNAME.equals(normalized)) {
            throw new IllegalArgumentException("travel.auth.login-lock-scope must be one of ["
                    + SCOPE_USERNAME_IP + ", " + SCOPE_USERNAME + "], got: "
                    + (normalized.isEmpty() ? "<blank>" : normalized));
        }
        return normalized;
    }

    private String pairKey(String username, String ip) { return nsPrefix + "login:fail:" + keyId(username) + ":" + ip; }
    private String pairLockKey(String username, String ip) { return nsPrefix + "login:lock:" + keyId(username) + ":" + ip; }

    /** (用户名, IP) 维度是否处于退避锁定。 */
    public boolean isPairLocked(String username, String ip) {
        return Boolean.TRUE.equals(redis.opsForValue().getBit(pairLockKey(username, ip), 0));
    }

    /** 记一次失败；达到阈值则按指数退避锁定（计数观察窗取缺省）。 */
    public void recordFailure(String username, String ip, int maxFailures, int baseLockMinutes) {
        recordFailure(username, ip, maxFailures, baseLockMinutes, DEFAULT_FAIL_WINDOW_MINUTES);
    }

    /** 记一次失败；达到阈值则按指数退避锁定。
     *  计数存活期=max(windowMinutes, 本次锁定时长)：锁定期内不计数，计数须活过锁到期，
     *  下一次失败才会接着上一级升级；每次失败续期=滑动观察窗。 */
    public void recordFailure(String username, String ip, int maxFailures, int baseLockMinutes, int windowMinutes) {
        String counter = pairKey(username, ip);
        Long fails = redis.opsForValue().increment(counter);
        long counterTtlMinutes = Math.max(1, windowMinutes);
        if (fails != null && fails >= maxFailures) {
            long backoff = backoffMinutes(fails, maxFailures, baseLockMinutes);   // 15/30/60 分钟封顶
            String lock = pairLockKey(username, ip);
            redis.opsForValue().setBit(lock, 0, true);
            redis.expire(lock, Duration.ofMinutes(backoff));
            counterTtlMinutes = Math.max(counterTtlMinutes, backoff);
        }
        redis.expire(counter, Duration.ofMinutes(counterTtlMinutes));
    }

    static long backoffMinutes(long fails, int maxFailures, int base) {
        int over = (int) Math.min(3, Math.max(0, fails - maxFailures));        // 每再失败一次翻倍，封顶 8×
        return Math.min(480L, (long) base << over);
    }

    public void clear(String username, String ip) {
        redis.delete(pairKey(username, ip));
        redis.delete(pairLockKey(username, ip));
    }
}
