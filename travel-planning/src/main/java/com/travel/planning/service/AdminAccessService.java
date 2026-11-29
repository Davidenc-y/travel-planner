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

    /** 白名单只读视图（D3 用户管理面展示用；调用方禁改写）。 */
    public Set<Long> whitelistSnapshot() {
        return Set.copyOf(props.getUserIds());
    }
}
