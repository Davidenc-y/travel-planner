package com.travel.common.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 认证令牌服务（M6-25：JWT 签发/解析中立化）。
 *
 * <p>自 {@code com.travel.planning.util.JwtUtil} 下沉至 travel-common：
 * MVC 侧 {@code JwtAuthInterceptor} 与未来 WebFlux 侧
 * {@code ReactiveJwtAuthFilter} 共用同一套 JWT 逻辑（M6-6-R1 §2.4 [P1]），
 * 行为与旧 JwtUtil 完全等价（含 F84 唯一 jti）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Component
public class TokenAuthServiceImpl implements TokenAuthService {

    private final String secret;
    private final long expiration;
    private final long refreshExpiration;
    /** M21-4：token type 强校验开关（默认 true；false=回退为纯验签，回滚用）。 */
    private final boolean enforceType;

    @org.springframework.beans.factory.annotation.Autowired
    public TokenAuthServiceImpl(
            @Value("${jwt.secret:}")
            String secret,
            @Value("${jwt.expiration:7200000}") long expiration, // CN-K5：86400000→7200000（24h→2h 泄露窗收紧；审计代行授权；回退=三载体回 86400000）
            @Value("${jwt.refresh-expiration:604800000}") long refreshExpiration,
            // CI-A4：死信前缀对齐——原错挂 travel. 前缀的 enforce-type 键在 yml 顶层 jwt:
            // 面下无此载体（恒落码默认 true），与同类 jwt.secret/jwt.expiration 前缀对齐后接通 yml 面。
            @Value("${jwt.enforce-type:true}") boolean enforceType) {
        // M21-1（SEC-01-01/D-04-001）：受控配置不再提供可用默认密钥；
        // secret 为空即启动失败（fail-fast），拒绝"空密钥静默放行"。
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "[TokenAuthService] jwt.secret 未配置（受控配置不携带默认密钥，M21-1）："
                            + "请设置环境变量 JWT_SECRET，或在 application-local.yml 显式配置 jwt.secret（仅本地开发）");
        }
        // S-E3（SEC D-04-001 清偿）：弱密钥强度门槛——<32 字符 fail-fast（HS256 需 ≥256 位熵）。
        // 不自动轮换（人工流程）：轮换后旧 token 全失效，用户重新登录即可，无数据迁移面。
        if (secret.length() < 32) {
            throw new IllegalStateException(
                    "[TokenAuthService] jwt.secret 强度不足（长度 " + secret.length() + " < 32 字符，D-04-001）："
                            + "迁移指引：生成强随机密钥（如 openssl rand -base64 48）写入 .env 的 JWT_SECRET 后重启；"
                            + "换钥后旧 token 全部失效，用户需重新登录（无数据迁移面）");
        }
        this.secret = secret;
        this.expiration = expiration;
        this.refreshExpiration = refreshExpiration;
        this.enforceType = enforceType;
    }

    /** 兼容构造（测试/显式装配）：默认启用 type 强校验。 */
    public TokenAuthServiceImpl(String secret, long expiration, long refreshExpiration) {
        this(secret, expiration, refreshExpiration, true);
    }

    /**
     * M21-4（SEC-01-02 止血）：accessToken 专用校验——验签之外还要求
     * type=access（enforceType 开关控制）；refreshToken 冒充 access 在此被拒绝。
     */
    public boolean validateAccessToken(String token) {
        return validateToken(token) && (!enforceType || "access".equals(getTokenType(token)));
    }

    /** M21-4：refreshToken 专用校验（/auth/refresh 只收 refresh）。 */
    public boolean validateRefreshToken(String token) {
        return validateToken(token) && (!enforceType || "refresh".equals(getTokenType(token)));
    }

    /** 令牌类型（access/refresh；解析失败=null）。CV-I1⑧/CV 审计：仅类内自用，自接口退役并收窄为私有。 */
    private String getTokenType(String token) {
        try {
            return parseToken(token).get("type", String.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** CV-F5（op3）：刷新令牌剩余有效期 ms（重放吊销 TTL 源；解析失败=0）。 */
    public long getRefreshExpirationMs(String token) {
        try {
            java.util.Date exp = parseToken(token).getExpiration();
            return exp == null ? 0L : Math.max(0L, exp.getTime() - System.currentTimeMillis());
        } catch (Exception e) {
            return 0L;
        }
    }

    /** M21-4（SEC-01-03）：jti 读取（登出吊销键）。 */
    public String getJti(String token) {
        try {
            return parseToken(token).getId();
        } catch (Exception e) {
            return null;
        }
    }

    /** M21-4（SEC-01-03）：剩余有效期毫秒（吊销 TTL 上界；已过期返回 -1）。 */
    public long getRemainingMillis(String token) {
        try {
            long exp = parseToken(token).getExpiration().getTime();
            return Math.max(0L, exp - System.currentTimeMillis());
        } catch (Exception e) {
            return -1L;
        }
    }

    public String generateAccessToken(Long userId, String username) {
        return generateAccessToken(userId, username, 0); // 旧签名委托 0=存量令牌兼容面
    }

    public String generateRefreshToken(Long userId, String username) {
        return generateRefreshToken(userId, username, 0);
    }

    /** CV-D2：带令牌版本签发（tv claim；重置密码/禁用递增后旧令牌失效面）。 */
    @Override
    public String generateAccessToken(Long userId, String username, int tokenVersion) {
        return generateToken(userId, username, expiration, "access", tokenVersion);
    }

    /** CV-D2：带令牌版本签发（刷新链同写 tv）。 */
    @Override
    public String generateRefreshToken(Long userId, String username, int tokenVersion) {
        return generateToken(userId, username, refreshExpiration, "refresh", tokenVersion);
    }

    /** CV-D2：读 tv claim（缺 claim 视为 0；解析失败=0）。 */
    @Override
    public int getTokenVersion(String token) {
        try {
            Object tv = parseToken(token).get("tv");
            return tv instanceof Number n ? n.intValue() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public Long getUserIdFromToken(String token) {
        return parseToken(token).get("userId", Long.class);
    }

    public String getUsernameFromToken(String token) {
        return parseToken(token).getSubject();
    }

    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String generateToken(Long userId, String username, long exp, String type, int tokenVersion) {
        SecretKey key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", userId);
        claims.put("type", type);
        // CV-D2：tv=令牌版本（缺省 0=存量令牌兼容；重置密码/禁用递增后旧令牌 40310 面）
        claims.put("tv", tokenVersion);
        return Jwts.builder()
                .claims(claims)
                .subject(username)
                // F84：增加唯一 jti，保证同一秒内多次签发（登录/刷新）的 token 互不相同，
                // 满足 TC-02c "刷新返回新 accessToken" 断言，并提升 token 唯一性与可撤销粒度。
                .id(UUID.randomUUID().toString())
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + exp))
                // CV-F5（op2）：算法钉死 HS256（防 alg 混淆面——签发与校验双面显式）
                .signWith(key, io.jsonwebtoken.SignatureAlgorithm.HS256)
                .compact();
    }

    private Claims parseToken(String token) {
        SecretKey key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        return Jwts.parser()
                .verifyWith(key)
                // CV-F5（op2）：时钟偏移窗显式 0（builder 面=校验面无宽松缺省）
                .setAllowedClockSkewSeconds(0)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
