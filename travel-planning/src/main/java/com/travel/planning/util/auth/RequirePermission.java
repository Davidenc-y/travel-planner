package com.travel.planning.util.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * CW-D6：管理端权限码声明（方法优先于类；消费面=AdminAccessInterceptor）。
 * 权限判定走 {@link AdminAccessService#hasPermission}（rbac 关=isAdmin 旧行为）。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {

    /** 权限码（如 task:view / attraction:edit；"*" 由矩阵侧承载，不在此声明）。 */
    String value();
}
