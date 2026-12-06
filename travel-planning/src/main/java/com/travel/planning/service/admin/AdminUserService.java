package com.travel.planning.service.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.travel.common.exception.ErrorCode;
import com.travel.common.entity.admin.AdminOperationLog;
import com.travel.common.entity.user.User;
import com.travel.planning.repository.AdminOperationLogMapper;
import com.travel.planning.repository.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CV-D3：管理用户服务（分页/角色/状态/重置密码 + 三守卫 + 审计）。
 *
 * <p>守卫：对自己改角色/禁用=40312；取消/禁用最后一个活跃管理员=40311（409）；
 * 用户不存在=40404（40404 语义=资源不存在面，message 载体化）。禁用与重置密码均
 * token_version+1（旧令牌 40310 失效面）。审计行 detail **不含密码**；审计写入失败
 * 只 log.warn 不阻断主操作（best-effort 同族口径）。email 脱敏=首字符+***@域名。</p>
 */
@Slf4j
@Service
public class AdminUserService {

    private static final Set<String> VALID_ROLES = Set.of("USER", "ADMIN");

    private final UserMapper userMapper;

    private final AdminOperationLogMapper adminOperationLogMapper;

    private final com.travel.planning.service.AdminAccessService adminAccessService;

    /** CX-A4：口令策略单源（重置入口校验，与注册同源）。 */
    private final com.travel.common.auth.PasswordPolicy passwordPolicy;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AdminUserService(UserMapper userMapper, AdminOperationLogMapper adminOperationLogMapper,
                            com.travel.planning.service.AdminAccessService adminAccessService,
                            com.travel.common.auth.PasswordPolicy passwordPolicy) {
        this.userMapper = userMapper;
        this.adminOperationLogMapper = adminOperationLogMapper;
        this.adminAccessService = adminAccessService;
        this.passwordPolicy = passwordPolicy;
    }

    /** 分页行视图（email 脱敏面）。 */
    public record AdminUserRow(Long id, String username, String email, String role,
                               Integer status, LocalDateTime createdAt) {
    }

    public record AdminUserPage(long total, int page, int size, List<AdminUserRow> rows) {
    }

    public AdminUserPage page(String keyword, String role, Integer status, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100)); // size 钳 ≤100（方案字面）
        LambdaQueryWrapper<User> w = new LambdaQueryWrapper<>();
        if (keyword != null && !keyword.isBlank()) {
            String escaped = keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            w.and(q -> q.likeRight(User::getUsername, escaped)
                    .or().likeRight(User::getEmail, escaped)); // 前缀匹配面
        }
        if (role != null && !role.isBlank()) {
            w.eq(User::getRole, role);
        }
        if (status != null) {
            w.eq(User::getStatus, status);
        }
        long total = nullSafe(userMapper.selectCount(w));
        w.orderByDesc(User::getCreatedAt);
        List<User> users = userMapper.selectList(w.last(
                "LIMIT " + ((long) (safePage - 1) * safeSize) + ", " + safeSize));
        List<AdminUserRow> rows = new ArrayList<>();
        for (User u : nullSafeList(users)) {
            rows.add(new AdminUserRow(u.getId(), u.getUsername(), maskEmail(u.getEmail()),
                    u.getRole(), u.getStatus(), u.getCreatedAt()));
        }
        return new AdminUserPage(total, safePage, safeSize, rows);
    }

    /** 角色改派（守卫：self=40312/最后活跃管理员=40311/不存在=40404）。 */
    public void changeRole(Long operatorId, Long targetId, String role, String ip) {
        requireNotSelf(operatorId, targetId);
        User target = requireUser(targetId);
        if (!VALID_ROLES.contains(role)) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ADMIN_ROLE_INVALID,
                    "role 取值不合法");
        }
        if ("USER".equals(role) && "ADMIN".equals(target.getRole())
                && target.getStatus() != null && target.getStatus() == 1
                && adminAccessService.countActiveAdmins() <= 1) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ADMIN_LAST_ADMIN,
                    "不能移除或禁用最后一个活跃管理员");
        }
        target.setRole(role);
        userMapper.updateById(target);
        adminAccessService.evict(targetId); // CW-D6（S-20）：角色变更驱逐判定缓存
        audit("ROLE_CHANGE", operatorId, targetId, Map.of("role", role), ip);
    }

    /** 状态改派（禁用面同时 token_version+1=旧令牌 40310 失效）。 */
    public void changeStatus(Long operatorId, Long targetId, Integer status, String ip) {
        requireNotSelf(operatorId, targetId);
        User target = requireUser(targetId);
        if (status == null || (status != 0 && status != 1)) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ADMIN_STATUS_INVALID,
                    "status 取值不合法");
        }
        if (status == 0 && "ADMIN".equals(target.getRole())
                && target.getStatus() != null && target.getStatus() == 1
                && adminAccessService.countActiveAdmins() <= 1) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ADMIN_LAST_ADMIN,
                    "不能移除或禁用最后一个活跃管理员");
        }
        target.setStatus(status);
        if (status == 0) {
            bumpTokenVersion(target);
        }
        userMapper.updateById(target);
        adminAccessService.evict(targetId); // CW-D6（S-20）：状态变更驱逐判定缓存
        audit("STATUS_CHANGE", operatorId, targetId, Map.of("status", status), ip);
    }

    /** 重置密码（CX-A4 口令策略单源：8~64/字母数字/弱口令表/含用户名；BCrypt + token_version+1；detail 不含密码）。 */
    public void resetPassword(Long operatorId, Long targetId, String newPassword, String ip) {
        User target = requireUser(targetId);
        // CX-A4（S-4）：内联强度判断退役 → 与注册同源单点；文案固定串，不含口令片段
        if (passwordPolicy.rejectReason(newPassword, target.getUsername()) != null) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.PASSWORD_TOO_WEAK,
                    "密码强度不足（8~64 位、需含字母与数字、不可为常见弱口令或包含用户名）");
        }
        target.setPassword(passwordEncoder.encode(newPassword));
        bumpTokenVersion(target);
        userMapper.updateById(target);
        adminAccessService.evict(targetId); // CW-D6（S-20）：重置密码驱逐判定缓存
        audit("PASSWORD_RESET", operatorId, targetId,
                Map.of("tokenVersion", target.getTokenVersion() == null ? 0 : target.getTokenVersion()), ip);
    }

    // ===== 守卫/工具面 =====

    private void requireNotSelf(Long operatorId, Long targetId) {
        if (operatorId != null && operatorId.equals(targetId)) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ADMIN_SELF_OPERATION, "不能对自己执行该操作");
        }
    }

    private User requireUser(Long targetId) {
        User u = targetId == null ? null : userMapper.selectById(targetId);
        if (u == null) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.SESSION_NOT_FOUND, "用户不存在");
        }
        return u;
    }

    private void bumpTokenVersion(User u) {
        int cur = u.getTokenVersion() == null ? 0 : u.getTokenVersion();
        u.setTokenVersion(cur + 1);
    }

    private void audit(String action, Long operatorId, Long targetId, Map<String, Object> detail, String ip) {
        try {
            AdminOperationLog logRow = new AdminOperationLog();
            logRow.setAdminId(operatorId);
            logRow.setAction(action);
            logRow.setTargetType("USER");
            logRow.setTargetId(targetId == null ? null : String.valueOf(targetId));
            logRow.setDetail(com.travel.common.util.JsonUtils.toJson(detail));
            logRow.setIp(ip);
            adminOperationLogMapper.insert(logRow);
        } catch (Exception e) {
            log.warn("[AdminUser] 审计写入失败（不阻断主操作）: action={}, error={}", action, e.getMessage());
        }
    }

    private static String maskEmail(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            return email;
        }
        int at = email.indexOf('@');
        return email.charAt(0) + "***" + email.substring(at);
    }

    private static long nullSafe(Long v) {
        return v == null ? 0L : v;
    }

    private static List<User> nullSafeList(List<User> list) {
        return list == null ? List.of() : list;
    }
}
