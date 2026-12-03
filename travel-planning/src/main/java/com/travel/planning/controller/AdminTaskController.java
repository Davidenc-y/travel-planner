package com.travel.planning.controller;

import com.travel.common.result.R;
import com.travel.planning.util.auth.RequirePermission;
import com.travel.planning.service.admin.AdminAttractionService;
import com.travel.planning.util.auth.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CW-D2b + CW 审计修复：任务中心代理（planning /api/v1/admin/** 拦截组；list / batch / get / retry）。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/tasks")
public class AdminTaskController {

    /** CW-D2b：planning 侧查询对象（字段同 knowledge TaskQuery，避免跨模块 dto 依赖）。 */
    @lombok.Data
    public static class TaskQueryQuery {
        private String status;
        private String type;
        private Long operatorId;
        private Long attractionId;
        private String from;
        private String to;
        private List<String> ids;
        private int page = 1;
        private int size = 20;
    }

    /** CW 审计修复：批量按 taskId 查询请求体（对接前端 TaskPoller / task-store 刷新续查）。 */
    @lombok.Data
    public static class BatchTaskRequest {
        private List<String> ids;
    }

    private final AdminAttractionService service;

    @RequirePermission("task:view")
    @GetMapping
    public R<Map<String, Object>> list(@ModelAttribute TaskQueryQuery q) {
        Map<String, Object> params = new LinkedHashMap<>();
        if (q != null) {
            if (q.getStatus() != null && !q.getStatus().isBlank()) {
                params.put("status", q.getStatus());
            }
            if (q.getType() != null && !q.getType().isBlank()) {
                params.put("type", q.getType());
            }
            if (q.getOperatorId() != null) {
                params.put("operatorId", q.getOperatorId());
            }
            if (q.getAttractionId() != null) {
                params.put("attractionId", q.getAttractionId());
            }
            if (q.getFrom() != null && !q.getFrom().isBlank()) {
                params.put("from", q.getFrom());
            }
            if (q.getTo() != null && !q.getTo().isBlank()) {
                params.put("to", q.getTo());
            }
            if (q.getIds() != null && !q.getIds().isEmpty()) {
                List<String> clean = q.getIds().stream()
                        .filter(s -> s != null && !s.isBlank()).distinct().limit(100).toList();
                if (!clean.isEmpty()) {
                    params.put("ids", clean);
                }
            }
            params.put("page", Math.max(1, q.getPage()));
            params.put("size", q.getSize());
        }
        return R.ok(service.listTasks(params));
    }

    /** CW 审计修复：补齐 POST /api/v1/admin/tasks/batch（修复 TaskPoller 每秒 404/405 断链）。 */
    @RequirePermission("task:view")
    @PostMapping("/batch")
    public R<Map<String, Object>> batch(@RequestBody(required = false) BatchTaskRequest req) {
        List<String> clean = req == null || req.getIds() == null ? List.of()
                : req.getIds().stream().filter(s -> s != null && !s.isBlank()).distinct().limit(100).toList();
        if (clean.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("total", 0L);
            empty.put("page", 1);
            empty.put("size", 0);
            empty.put("rows", List.of());
            return R.ok(empty);
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ids", clean);
        params.put("page", 1);
        params.put("size", clean.size());
        return R.ok(service.listTasks(params));
    }

    @RequirePermission("task:view")
    @GetMapping("/{taskId}")
    public R<Map<String, Object>> get(@PathVariable String taskId) {
        return R.ok(service.task(taskId));
    }

    @RequirePermission("task:retry")
    @PostMapping("/{taskId}/retry")
    public R<Map<String, String>> retry(@PathVariable String taskId, HttpServletRequest request) {
        return R.ok(service.retryTask(operatorId(), taskId, clientIp(request)));
    }

    private static Long operatorId() {
        return UserContextHolder.getUserIdOrNull();
    }

    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        return xff == null || xff.isBlank() ? request.getRemoteAddr() : xff.split(",")[0].trim();
    }
}
