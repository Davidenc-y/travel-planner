package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.common.web.guard.RateLimitInterceptor;
import com.travel.planning.service.admin.AdminUserService;
import com.travel.planning.util.auth.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import com.travel.planning.util.auth.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * CV-D3：管理用户端点（/api/v1/admin/users；**鉴权面=既有 AdminAccessInterceptor 组**，
 * 控制器零新增鉴权代码——书写惯例随 AdminReliabilityController）。operator=登录上下文
 * （不信任客户端）；ip=X-Forwarded-For 首段或 remoteAddr。
 */
@RestController
@RequestMapping("/api/v1/admin/users")
public class AdminUserController {

    private final AdminUserService adminUserService;

    public AdminUserController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    public record RoleBody(String role) {
    }

    public record StatusBody(Integer status) {
    }

    public record ResetPasswordBody(String newPassword) {
    }

    @RequirePermission("user:view")
    @GetMapping
    public R<AdminUserService.AdminUserPage> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.ok(adminUserService.page(keyword, role, status, page, size));
    }

    @RequirePermission("user:role")
    @PutMapping("/{id}/role")
    public R<Void> changeRole(@PathVariable Long id, @RequestBody RoleBody body,
                              HttpServletRequest request) {
        adminUserService.changeRole(operatorId(), id,
                body == null ? null : body.role(), clientIp(request));
        return R.ok(null);
    }

    @RequirePermission("user:status")
    @PutMapping("/{id}/status")
    public R<Void> changeStatus(@PathVariable Long id, @RequestBody StatusBody body,
                                HttpServletRequest request) {
        adminUserService.changeStatus(operatorId(), id,
                body == null ? null : body.status(), clientIp(request));
        return R.ok(null);
    }

    @RequirePermission("user:password")
    @PostMapping("/{id}/reset-password")
    public R<Void> resetPassword(@PathVariable Long id, @RequestBody ResetPasswordBody body,
                                 HttpServletRequest request) {
        adminUserService.resetPassword(operatorId(), id,
                body == null ? null : body.newPassword(), clientIp(request));
        return R.ok(null);
    }

    private static Long operatorId() {
        return UserContextHolder.getUserIdOrNull();
    }

    /** X-Forwarded-For 首段优先，remoteAddr 兜底（方案字面 ip 面）。 */
    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
