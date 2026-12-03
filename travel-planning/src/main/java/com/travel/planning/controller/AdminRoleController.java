package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.planning.config.AdminCapabilityCatalog;
import com.travel.planning.util.auth.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * CV-D4：角色枚举+能力矩阵展示面（/api/v1/admin/roles；鉴权=既有 AdminAccessInterceptor
 * 组）。授权变更仍走 D3 role 端点（两角色体系下授权/回收=改角色；矩阵=多角色预留展示
 * 与前端过滤依据）。
 */
@RestController
@RequestMapping("/api/v1/admin/roles")
public class AdminRoleController {

    /** 角色枚举说明（静态两角色面）。 */
    public record RoleInfo(String role, String label, String description) {
    }

    private static final List<RoleInfo> ROLES = List.of(
            new RoleInfo("USER", "普通用户", "基础旅行规划与聊天能力"),
            new RoleInfo("ADMIN", "管理员", "用户管理/景点运维/看板与运维能力（CV-D2 起查库判定）"));

    private final AdminCapabilityCatalog catalog;

    public AdminRoleController(AdminCapabilityCatalog catalog) {
        this.catalog = catalog;
    }

    @RequirePermission("role:view")
    @GetMapping
    public R<List<RoleInfo>> roles() {
        return R.ok(ROLES);
    }

    @RequirePermission("role:view")
    @GetMapping("/capabilities")
    public R<Map<String, AdminCapabilityCatalog.Capability>> capabilities() {
        return R.ok(catalog.capabilities());
    }
}
