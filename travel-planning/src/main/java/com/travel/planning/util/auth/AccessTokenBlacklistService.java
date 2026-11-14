package com.travel.planning.util.auth;

import com.agentic.framework.core.namespace.AgenticNamespaceKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import com.agentic.framework.core.AgenticNamespace;

import java.time.Duration;

/**
 * accessToken 吊销黑名单（M21-4，SEC-01-03 止血）。
 *
 * <p>登出时把当前 access token 的 jti 写入 Redis（TTL=令牌剩余有效期），
 * {@code JwtAuthInterceptor} 对每个已解析请求先查黑名单——登出后旧 token
 * 立即失效，不再存在"泄露 token 登出后仍可用至 24h"的窗口。</p>
 *
 * <p>键空间：{@code {agentic.namespace}:jwt:blacklist:{jti}}；值恒为 "1"。
 * Redis 不可用时 {@code isRevoked} 降级方向由 {@code travel.auth.blacklist-fail-mode}
 * 决定（BW-3，决策点①；与网关 ReactiveJwtAuthFilter 失效判定同语义，E-115）：
 * <b>strict（默认）=安全关闭方向</b>——Redis 异常按"已吊销"放行拦截（fail-closed，
 * 故障面=登录用户被 401，Redis 恢复即愈；宁可误杀不放过已登出 token）；lenient=回退键，
 * 按"未吊销"放行（fail-open 保可用性，与登出删 refresh 的既有 Redis 依赖同级）。
 * 未知取值按 strict 处理（安全关闭方向）。{@code revoke} 写入失败恒仅告警
 * （失效标记写不进=登出后旧 token 可用至过期的固有披露，两模式一致不改）。</p>
 */
@Slf4j
@Service
public class AccessTokenBlacklistService {

    /** 降级回退键取值（BW-3：仅该值走 fail-open，其余一律 strict 安全关闭） */
    private static final String MODE_LENIENT = "lenient";

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    /** strict（默认）=Redis 异常按已吊销拦截；lenient=按未吊销放行 */
    private final boolean lenientMode;

    public AccessTokenBlacklistService(
            StringRedisTemplate redisTemplate,
            @Value("${agentic.namespace}") String namespace,
            @Value("${travel.auth.blacklist-fail-mode:strict}") String failMode) {
        this.redisTemplate = redisTemplate;
        this.keyPrefix = AgenticNamespace.of(namespace).prefix() + "jwt:blacklist:";
        this.lenientMode = MODE_LENIENT.equalsIgnoreCase(failMode);
    }

    /** 吊销指定 jti（ttlMillis<=0 或 jti 为空时忽略）。 */
    public void revoke(String jti, long ttlMillis) {
        if (jti == null || jti.isBlank() || ttlMillis <= 0) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(keyPrefix + jti, "1", Duration.ofMillis(ttlMillis));
            log.info("[Auth] accessToken 已吊销: jti={}, ttlMs={}", jti, ttlMillis);
        } catch (Exception e) {
            log.warn("[Auth] 黑名单写入失败（登出后旧 token 可能仍可用至过期）: {}", e.getMessage());
        }
    }

    /** 是否已吊销（Redis 异常按 failMode 降级：strict=拦截（安全关闭），lenient=放行（回退键））。 */
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(keyPrefix + jti));
        } catch (Exception e) {
            if (lenientMode) {
                log.debug("[Auth] 黑名单查询降级为未吊销（lenient，Redis 异常）: {}", e.getMessage());
                return false;
            }
            log.warn("[Auth] 黑名单查询降级为已吊销拦截（strict 安全关闭，Redis 异常）: {}", e.getMessage());
            return true;
        }
    }
}
