package com.travel.planning.service;

import com.agentic.framework.core.namespace.AgenticNamespaceKeys;
import com.travel.common.auth.TokenAuthService;
import com.travel.common.entity.user.User;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.core.AgenticNamespace;
import com.travel.planning.repository.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 用户服务
 *
 * <p>M2-4-F18 增强：refreshToken 存入 Redis，支持 Token 刷新；
 * M3-7 收口：头像更新走本服务（AvatarController 不再直连 Mapper）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserMapper userMapper;
    // M6-25：JWT 逻辑下沉 travel-common（TokenAuthService），行为与旧 JwtUtil 等价
    private final TokenAuthService tokenAuthService;
    private final StringRedisTemplate redisTemplate;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /** CV-F5（op3/op4）：重放吊销与锁定参数（缺省即回退值形态）。 */
    @Value("${travel.auth.refresh-replay-revoke:true}")
    private boolean refreshReplayRevoke;

    @Value("${travel.auth.login-max-failures:5}")
    private int loginMaxFailures;

    @Value("${travel.auth.login-lock-minutes:15}")
    private int loginLockMinutes;

    @Value("${agentic.namespace}")
    private String namespace = "travel";
    private static final long REFRESH_TOKEN_TTL_DAYS = 7;
    /** M5-1：邮箱格式（与前端一致） */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    /** M5-1：邮箱最大长度（表结构 VARCHAR(100)） */
    private static final int EMAIL_MAX_LENGTH = 100;

    /**
     * 注册（注册即登录，返回 Token 对）
     */
    public Map<String, Object> register(String username, String password, String email) {
        if (userMapper.findByUsername(username) != null) {
            throw new BusinessException(ErrorCode.USERNAME_EXISTS, "用户名已存在");
        }
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setEmail(email);
        userMapper.insert(user);
        log.info("用户注册成功: id={}, username={}", user.getId(), username);
        return generateTokenPair(user);
    }

    /**
     * 登录
     */
    /** CV-F5（op4）：登录失败锁定键（login:lock:{username}）。 */
    private String loginLockKey(String username) {
        return AgenticNamespace.of(namespace).prefix() + "login:lock:" + username;
    }

    /** CV-F5（op4）：失败计数键（login:fail:{username}）。 */
    private String loginFailKey(String username) {
        return AgenticNamespace.of(namespace).prefix() + "login:fail:" + username;
    }

    public Map<String, Object> login(String username, String password) {
        // CV-F5（op4）：锁定窗内直接拒绝（15 分钟窗 ≥5 次失败→锁 15 分钟）
        int maxFailures = loginMaxFailures;
        int lockMinutes = loginLockMinutes;
        if (Boolean.TRUE.equals(redisTemplate.opsForValue().getBit(loginLockKey(username), 0))) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "尝试次数过多，请稍后再试");
        }
        User user = userMapper.findByUsername(username);
        if (user == null || !passwordEncoder.matches(password, user.getPassword())) {
            Long fails = redisTemplate.opsForValue().increment(loginFailKey(username));
            if (fails != null && fails == 1L) {
                redisTemplate.expire(loginFailKey(username), java.time.Duration.ofMinutes(lockMinutes));
            }
            if (fails != null && fails >= maxFailures) {
                redisTemplate.opsForValue().setBit(loginLockKey(username), 0, true);
                redisTemplate.expire(loginLockKey(username), java.time.Duration.ofMinutes(lockMinutes));
                redisTemplate.delete(loginFailKey(username));
            }
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }
        redisTemplate.delete(loginFailKey(username));
        log.info("用户登录成功: id={}, username={}", user.getId(), username);
        return generateTokenPair(user);
    }

    /**
     * 按 ID 取必须存在的用户（不存在抛 40404）。CV-I1⑧/CV 审计：原 findById 仅类内自用，
     * 自 UserService 接口退役并收窄为私有。
     */
    private User requireExistingUser(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND, "用户不存在");
        }
        return user;
    }

    /** M3-7：可空查询（头像清理等 best-effort 场景） */
    public User getById(Long userId) {
        return userMapper.selectById(userId);
    }

    /** M3-7：更新头像 URL（独立事务） */
    @Transactional
    public void updateAvatar(Long userId, String avatarUrl) {
        User user = new User();
        user.setId(userId);
        user.setAvatar(avatarUrl);
        userMapper.updateById(user);
    }

    /**
     * M5-1：绑定邮箱（注册未填时后补；格式校验 + 唯一性查重）。
     */
    @Transactional
    public void updateEmail(Long userId, String email) {
        String normalized = email == null ? "" : email.trim();
        if (normalized.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邮箱不能为空");
        }
        if (normalized.length() > EMAIL_MAX_LENGTH || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邮箱格式不正确");
        }
        User existing = userMapper.findByEmail(normalized);
        if (existing != null && !existing.getId().equals(userId)) {
            throw new BusinessException(ErrorCode.EMAIL_EXISTS.code(), ErrorCode.EMAIL_EXISTS.message());
        }
        User user = new User();
        user.setId(userId);
        user.setEmail(normalized);
        userMapper.updateById(user);
        log.info("邮箱绑定成功: userId={}, email={}", userId, normalized);
    }

    /**
     * 刷新 Token
     */
    public Map<String, Object> refreshToken(String refreshToken) {
        // M21-4（SEC-01-02）：refresh 端点只收 refresh 类型（access 冒充 refresh 被拒）
        if (!tokenAuthService.validateRefreshToken(refreshToken)) {
            throw new BusinessException(ErrorCode.AUTH_TOKEN_INVALID, "refreshToken 无效或已过期");
        }

        Long userId = tokenAuthService.getUserIdFromToken(refreshToken);
        String username = tokenAuthService.getUsernameFromToken(refreshToken);

        String redisKey = refreshTokenPrefix() + userId;
        String storedToken = redisTemplate.opsForValue().get(redisKey);
        if (storedToken == null || !refreshToken.equals(storedToken)) {
            throw new BusinessException(ErrorCode.AUTH_TOKEN_EXPIRED, "refreshToken 已失效，请重新登录");
        }
        // CV-F5（op3）：重放吊销——首次使用记 used（TTL=刷新剩余期）；已用 jti 再现→
        // 吊销该用户全部刷新令牌+40101（键 travel.auth.refresh-replay-revoke 默认 true）
        String jti = tokenAuthService.getJti(refreshToken);
        String usedKey = AgenticNamespace.of(namespace).prefix() + "refresh:used:" + jti;
        if (refreshReplayRevoke) {
            String jtiStatus = redisTemplate.opsForValue().get(usedKey);
            if ("used".equals(jtiStatus)) {
                redisTemplate.delete(redisKey);
                log.warn("[Auth] refresh 重放检测：吊销该用户全部刷新令牌 userId={}", userId);
                throw new BusinessException(ErrorCode.UNAUTHORIZED, "检测到令牌重放，已吊销全部刷新令牌，请重新登录");
            }
        }

        User user = requireExistingUser(userId);

        if (refreshReplayRevoke) {
            long ttlMs = tokenAuthService.getRefreshExpirationMs(refreshToken);
            if (ttlMs > 0) {
                redisTemplate.opsForValue().set(usedKey, "used",
                        java.time.Duration.ofMillis(ttlMs));
            }
        }

        log.info("Token 刷新成功: userId={}", userId);
        return generateTokenPair(user);
    }

    /**
     * 退出登录（注销 refreshToken）
     */
    public void logout(Long userId) {
        String redisKey = refreshTokenPrefix() + userId;
        redisTemplate.delete(redisKey);
        log.info("用户退出登录: userId={}", userId);
    }

    /**
     * 生成 Token 对并存入 Redis
     */
    private Map<String, Object> generateTokenPair(User user) {
        // CV-D2：签发写 tv=user.tokenVersion（重置密码/禁用递增后旧令牌 40310 面）
        int tv = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        String accessToken = tokenAuthService.generateAccessToken(user.getId(), user.getUsername(), tv);
        String refreshToken = tokenAuthService.generateRefreshToken(user.getId(), user.getUsername(), tv);

        String redisKey = refreshTokenPrefix() + user.getId();
        redisTemplate.opsForValue().set(redisKey, refreshToken, REFRESH_TOKEN_TTL_DAYS, TimeUnit.DAYS);

        log.info("Token 对已生成并存储 Redis: userId={}, key={}", user.getId(), redisKey);

        return Map.of(
                "accessToken", accessToken,
                "refreshToken", refreshToken,
                "userId", user.getId(),
                "username", user.getUsername()
        );
    }

    private String refreshTokenPrefix() {
        return AgenticNamespace.of(namespace).prefix() + "refresh_token:";
    }
}
