package com.travel.planning.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.entity.user.User;
import com.travel.planning.config.AdminRoleProperties;
import com.travel.planning.repository.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * CV-D2：管理员判定（角色查库 + break-glass 白名单 + TTL 缓存）与账号态校验
 * （禁用/令牌版本，30s TTL）。M11-3 白名单单源语义升版：配置白名单优先
 * （break-glass）；roleEnabled=false=回退键（仅白名单=旧行为）。
 *
 * <p>缓存形态：userId → {判定 0|1, 过期时刻 nanoTime}；上限 1000（越限全清=简单
 * 淘汰面，TTL 60s 下无雪崩风险）。判定单点不变——16 处 isAdmin 调用点零改动。</p>
 */
@Slf4j
@Service
public class AdminAccessService {

    private final UserMapper userMapper;

    private final AdminRoleProperties props;

    /** userId → {0|1, 过期时刻(nanoTime)}；上限 1000 */
    private final ConcurrentMap<Long, long[]> roleCache = new ConcurrentHashMap<>();

    /** 账号态缓存（禁用/令牌版本；userId → {1|0, 过期时刻}；30s TTL） */
    private final ConcurrentMap<Long, long[]> accountStateCache = new ConcurrentHashMap<>();

    private static final int ACCOUNT_STATE_TTL_SECONDS = 30;

    private static final int ROLE_CACHE_LIMIT = 1000;

    public AdminAccessService(UserMapper userMapper, AdminRoleProperties props) {
        this.userMapper = userMapper;
        this.props = props;
    }

    /** CW-D6：角色读取（复用 isAdmin 的缓存+白名单面；无角色/非活跃=空串）。 */
    public String roleOf(Long userId) {
        if (userId == null || userId <= 0) {
            return "";
        }
        if (props.getUserIds().contains(userId)) {
            return "ADMIN"; // break-glass 白名单=ADMIN 全权
        }
        User u = userMapper.selectById(userId);
        return u != null && u.getStatus() != null && u.getStatus() == 1
                ? String.valueOf(u.getRole()) : "";
    }

    /** CW 审计修复：暴露 RBAC 总开关供拦截器决定是否放行非 ADMIN 具权角色。 */
    public boolean isRbacEnabled() {
        return props.isRbacEnabled();
    }

    /** CW-D6：权限判定——rbac 关=isAdmin 旧行为；开=矩阵（支持 "*"）；白名单恒真。 */
    public boolean hasPermission(Long userId, String code) {
        if (!props.isRbacEnabled()) {
            return isAdmin(userId);
        }
        if (props.getUserIds().contains(userId)) {
            return true;
        }
        String role = roleOf(userId);
        java.util.List<String> perms = props.getPermissions().getOrDefault(role, java.util.List.of());
        return perms.contains("*") || perms.contains(code);
    }

    /** CW-D6：权限列表下发（rbac 关=管理员 ["*"]/非管理员 []；开=矩阵展开）。 */
    public java.util.List<String> permissionsOf(Long userId) {
        if (!props.isRbacEnabled()) {
            return isAdmin(userId) ? java.util.List.of("*") : java.util.List.of();
        }
        if (props.getUserIds().contains(userId)) {
            return java.util.List.of("*");
        }
        return java.util.List.copyOf(props.getPermissions().getOrDefault(roleOf(userId), java.util.List.of()));
    }

    /** CW-D6（S-20）：角色/状态变更后驱逐缓存（账号态缓存键=Long userId 全量摘除该用户）。 */
    public void evict(Long userId) {
        if (userId == null) {
            return;
        }
        roleCache.remove(userId);
        accountStateCache.remove(userId);
    }

    public boolean isAdmin(Long userId) {
        if (userId == null || userId <= 0) {
            return false;
        }
        if (props.getUserIds().contains(userId)) {
            return true; // break-glass：配置白名单优先
        }
        if (!props.isRoleEnabled()) {
            return false; // 回退键：false=仅白名单（旧行为）
        }
        final long now = System.nanoTime();
        long[] cached = roleCache.get(userId);
        if (cached != null && cached[1] > now) {
            return cached[0] == 1L; // TTL 命中不查库
        }
        User u = userMapper.selectById(userId);
        boolean admin = u != null && "ADMIN".equals(u.getRole())
                && u.getStatus() != null && u.getStatus() == 1;
        if (roleCache.size() >= ROLE_CACHE_LIMIT) {
            roleCache.clear();
        }
        roleCache.put(userId, new long[]{admin ? 1L : 0L,
                now + props.getCacheTtlSeconds() * 1_000_000_000L});
        return admin;
    }

    /** 每次请求的账号态校验（禁用/令牌版本；30s TTL；版本不符=false=40310 面）。 */
    public boolean isTokenValidFor(Long userId, int tokenVersion) {
        if (userId == null || userId <= 0) {
            return false;
        }
        final long now = System.nanoTime();
        long[] cached = accountStateCache.get(userId);
        if (cached != null && cached[1] > now) {
            return cached[0] == 1L;
        }
        User u = userMapper.selectById(userId);
        boolean valid = u != null && u.getStatus() != null && u.getStatus() == 1
                && u.getTokenVersion() != null && u.getTokenVersion() == tokenVersion;
        accountStateCache.put(userId, new long[]{valid ? 1L : 0L,
                now + ACCOUNT_STATE_TTL_SECONDS * 1_000_000_000L});
        return valid;
    }

    /** 活跃管理员计数（role=ADMIN 且 status=1；D3 用户管理面消费）。 */
    public long countActiveAdmins() {
        Long count = userMapper.selectCount(new LambdaQueryWrapper<User>()
                .eq(User::getRole, "ADMIN")
                .eq(User::getStatus, 1));
        return count == null ? 0L : count;
    }
}
