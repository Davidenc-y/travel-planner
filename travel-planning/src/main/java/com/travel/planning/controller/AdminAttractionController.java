package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.planning.service.admin.AdminAttractionService;
import com.travel.planning.util.auth.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import com.travel.planning.util.auth.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * CV-D5（op3）：景点管理代理端点（/api/v1/admin/attractions；鉴权=既有
 * AdminAccessInterceptor 组）。operator=X-Operator-Id 由服务端按登录人填充
 * （不信任客户端头）；写操作审计（ATTRACTION_UPDATE/REINDEX/SCAN）。
 */
@RestController
@RequestMapping("/api/v1/admin/attractions")
public class AdminAttractionController {

    private final AdminAttractionService service;

    public AdminAttractionController(AdminAttractionService service) {
        this.service = service;
    }

    @RequirePermission("attraction:view")
    @GetMapping
    public R<Map<String, Object>> list(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer indexed,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.ok(service.list(city, type, keyword, indexed, page, size));
    }

    @RequirePermission("attraction:view")
    @GetMapping("/{id}")
    public R<Map<String, Object>> detail(@PathVariable Long id) {
        return R.ok(service.detail(id));
    }

    @RequirePermission("attraction:edit")
    @PutMapping("/{id}")
    public R<Map<String, String>> update(@PathVariable Long id,
                                         @RequestBody Map<String, Object> patch,
                                         HttpServletRequest request) {
        String taskId = service.update(operatorId(), id,
                patch == null ? Map.of() : patch, clientIp(request));
        return R.ok(Map.of("taskId", taskId == null ? "" : taskId));
    }

    @RequirePermission("attraction:reindex")
    @PostMapping("/{id}/reindex")
    public R<Map<String, String>> reindex(@PathVariable Long id, HttpServletRequest request) {
        String taskId = service.reindex(operatorId(), id, clientIp(request));
        return R.ok(Map.of("taskId", taskId == null ? "" : taskId));
    }

    @RequirePermission("attraction:view")   // CX-B3（v1.1 RBAC 一致性）：全控制器仅有的无注解只读端点补齐
    @GetMapping("/tasks/{taskId}")
    public R<Map<String, Object>> task(@PathVariable String taskId) {
        return R.ok(service.task(taskId));
    }

    @RequirePermission("attraction:scan")
    @PostMapping("/scan")
    public R<Map<String, Object>> scan(@RequestParam(required = false) Integer limit,
                                       HttpServletRequest request) {
        return R.ok(service.scan(operatorId(), limit, clientIp(request)));
    }

    @RequirePermission("attraction:view")   // CX-B3（v1.1 RBAC 一致性）：全控制器仅有的无注解只读端点补齐
    @GetMapping("/consistency")
    public R<Map<String, Object>> consistency() {
        return R.ok(service.consistency());
    }

    private static Long operatorId() {
        return UserContextHolder.getUserIdOrNull();
    }

    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
