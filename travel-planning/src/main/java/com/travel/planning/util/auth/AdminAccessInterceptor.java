package com.travel.planning.util.auth;

import com.travel.common.exception.BusinessException;
import com.travel.planning.service.AdminAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * BY-4e：admin 面纵深第二层（HandlerInterceptor 形态）——/api/v1/admin/** 在
 * JwtAuthInterceptor 之后校验 {@link AdminAccessService#isAdmin}（40307 拒绝）。
 * 既有控制器逐方法 isAdmin 调用保留（纵深不拆，双校验幂等）；匿名（上下文无
 * userId）同 40307 拒绝（admin 面无匿名语义）。异常经 GlobalExceptionHandler
 * 走与控制器一致的 403 响应形态。
 */
@Component
@RequiredArgsConstructor
public class AdminAccessInterceptor implements HandlerInterceptor {

    private final AdminAccessService adminAccessService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // BZ-audit6：CORS 预检放行——OPTIONS 不携带 Authorization（预检协议如此），拦截器
        // 抛 40307（原 40302）会杀死预检导致浏览器面整请求 Network Error（BY-4e 引入的浏览器面看板
        // 回归，BZ E2E 实弹抓出：curl 面无预检故正常）；真实鉴权仍由后续实际请求承担
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        Long userId = UserContextHolder.getUserIdOrNull();
        if (userId == null) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无管理员权限");
        }
        RequirePermission rp = null;
        if (handler instanceof org.springframework.web.method.HandlerMethod hm) {
            rp = hm.getMethodAnnotation(RequirePermission.class);
            if (rp == null) {
                rp = hm.getBeanType().getAnnotation(RequirePermission.class);
            }
        }
        // CW-D6 + CW 审计修复：rbac-enabled=true 且存在 @RequirePermission 时直接走权限矩阵判定
        // （支持非 ADMIN 角色按矩阵放行，无权抛 40313）；rbac-enabled=false 或无注解维持 isAdmin 旧行为。
        if (adminAccessService.isRbacEnabled() && rp != null) {
            if (!adminAccessService.hasPermission(userId, rp.value())) {
                throw new BusinessException(
                        com.travel.common.exception.ErrorCode.ADMIN_PERMISSION_DENIED);
            }
            return true;
        }
        if (adminAccessService.isAdmin(userId)) {
            if (rp != null && !adminAccessService.hasPermission(userId, rp.value())) {
                throw new BusinessException(
                        com.travel.common.exception.ErrorCode.ADMIN_PERMISSION_DENIED);
            }
            return true;
        }
        throw new BusinessException(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无管理员权限");
    }
}
