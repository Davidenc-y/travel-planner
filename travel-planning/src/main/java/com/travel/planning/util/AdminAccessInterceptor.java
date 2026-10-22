package com.travel.planning.util;

import com.travel.common.exception.BusinessException;
import com.travel.planning.service.AdminAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * BY-4e：admin 面纵深第二层（HandlerInterceptor 形态）——/api/v1/admin/** 在
 * JwtAuthInterceptor 之后校验 {@link AdminAccessService#isAdmin}（40302 拒绝）。
 * 既有控制器逐方法 isAdmin 调用保留（纵深不拆，双校验幂等）；匿名（上下文无
 * userId）同 40302 拒绝（admin 面无匿名语义）。异常经 GlobalExceptionHandler
 * 走与控制器一致的 403 响应形态。
 */
@Component
@RequiredArgsConstructor
public class AdminAccessInterceptor implements HandlerInterceptor {

    private final AdminAccessService adminAccessService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long userId = UserContextHolder.getUserIdOrNull();
        if (userId != null && adminAccessService.isAdmin(userId)) {
            return true;
        }
        throw new BusinessException(40302, "无管理员权限");
    }
}
