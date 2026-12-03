package com.travel.planning.service.admin;

import com.travel.common.exception.ErrorCode;
import com.travel.common.entity.admin.AdminOperationLog;
import com.travel.planning.client.KnowledgeAdminClient;
import com.travel.planning.repository.AdminOperationLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * CV-D5（op3）：景点管理代理服务（planning→knowledge Feign 面）。operator/
 * X-Operator-Id 由服务端按登录人填充（**不信任客户端**）；taskId 透传；审计
 * ATTRACTION_UPDATE/REINDEX/SCAN（detail=变更字段名列表，不记全文）；Feign 异常=
 * BusinessException(ErrorCode.EXTERNAL_API) 降级文案面（knowledge 不可达显式失败，禁吞）。
 */
@Slf4j
@Service
public class AdminAttractionService {

    private final KnowledgeAdminClient client;

    private final AdminOperationLogMapper auditMapper;

    public AdminAttractionService(KnowledgeAdminClient client, AdminOperationLogMapper auditMapper) {
        this.client = client;
        this.auditMapper = auditMapper;
    }

    /**
     * CV 审计修复（实弹抓出）：knowledge 各端点返回的是 R 信封（{code,message,data}），Feign 以裸 Map
     * 接收后原样透传会给前端造成双层包裹（前端契约=data 即载荷），且 R.fail（40404/40908/40010…）
     * 被当成功吞掉（编辑被拒却回 taskId=""、"保存成功"）。统一在代理层拆信封：code≠200→按原码抛
     * BusinessException；已是裸载荷（无 code 键）=原样返回（兼容既有测试夹具）。
     *
     * <p>二次修复（浏览器实弹）：失败信封经 knowledge 的 non_null 序列化后**没有 data 键**
     * （{"code":40010,"message":"…","timestamp":…}）；首版判定要求同时含 code 与 data，把真实失败
     * 信封当裸载荷透传=假成功（taskId=""）+ 假 ATTRACTION_UPDATE 审计行。信封判定不再依赖 data 键。</p>
     */
    @SuppressWarnings("unchecked")
    static <T> T unwrap(Map<String, Object> resp) {
        if (resp != null && resp.get("code") instanceof Number code
                && (resp.containsKey("data") || resp.containsKey("message"))) {
            if (code.intValue() != 200) {
                throw new com.travel.common.exception.BusinessException(code.intValue(),
                        String.valueOf(resp.getOrDefault("message", "knowledge 调用失败")));
            }
            return (T) resp.get("data");
        }
        return (T) resp;
    }

    /** 管理列表（透传+分页钳位；Feign 异常=50301 降级文案）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(String city, String type, String keyword, Integer indexed,
                                    int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        try {
            Map<String, Object> pageData = unwrap(client.listFiltered(city, type, keyword, indexed, safePage, safeSize));
            // 前端契约（D8）=data.rows+data.total；knowledge 分页体键名=list → 双键并存（list 保留给既有消费方）
            Map<String, Object> out = new LinkedHashMap<>();
            if (pageData != null) {
                out.putAll(pageData);
                if (pageData.containsKey("list") && !pageData.containsKey("rows")) {
                    out.put("rows", pageData.get("list"));
                }
            }
            return out;
        } catch (com.travel.common.exception.BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[AdminAttraction] list 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
    }

    /** 详情透传（50301 同面）。 */
    public Map<String, Object> detail(Long id) {
        try {
            return unwrap(client.getById(id));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] detail 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
    }

    /** 管理编辑（X-Operator-Id=服务端登录人；taskId 透传；审计 detail=变更字段名列表）。 */
    public String update(Long operatorId, Long id, Map<String, Object> patch, String ip) {
        Map<String, Object> resp;
        try {
            resp = unwrap(client.updateAttraction(id, patch == null ? Map.of() : patch, operatorId));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] update 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
        String taskId = str(resp == null ? null : resp.get("taskId"));
        audit("ATTRACTION_UPDATE", operatorId, id, patch == null ? Map.of() : patch.keySet(), ip);
        return taskId;
    }

    /** 重索引触发（taskId 透传+审计）。 */
    public String reindex(Long operatorId, Long id, String ip) {
        Map<String, Object> resp;
        try {
            resp = unwrap(client.reindex(id, operatorId));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] reindex 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
        String taskId = str(resp == null ? null : resp.get("taskId"));
        audit("REINDEX", operatorId, id, Set.of(), ip);
        return taskId;
    }

    /** 任务进度透传。 */
    public Map<String, Object> task(String taskId) {
        try {
            return unwrap(client.task(taskId));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] task 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
    }

    /** CW-D2b：任务中心列表透传（过滤+分页；Feign 异常=50301 同面）。 */
    public Map<String, Object> listTasks(java.util.Map<String, Object> q) {
        try {
            return unwrap(client.listTasks(q == null ? Map.of() : q));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[AdminAttraction] listTasks 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
    }

    /** CW-D2b：任务重试（取任务目标景点 → reindex 新任务；审计 TASK_RETRY）。 */
    @SuppressWarnings("unchecked")
    public Map<String, String> retryTask(Long operatorId, String taskId, String ip) {
        Map<String, Object> view = task(taskId);
        Object attractionId = view.get("targetId");
        if (!(attractionId instanceof Number num)) {
            // 旧任务无 targetId → 从 outbox 面（task 视图不含）→ 诚实失败
            throw new com.travel.common.exception.BusinessException(ErrorCode.PARAM_INVALID,
                    "任务不可重试（无目标景点）: " + taskId);
        }
        String newTaskId = reindex(operatorId, num.longValue(), ip);
        audit("TASK_RETRY", operatorId, num.longValue(), Map.of("taskId", taskId, "newTaskId", newTaskId), ip);
        return Map.of("taskId", newTaskId);
    }

    /** 手动扫描（审计 SCAN）。 */
    public Map<String, Object> scan(Long operatorId, Integer limit, String ip) {
        Map<String, Object> resp;
        try {
            resp = unwrap(client.scan(limit));
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] scan 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
        audit("SCAN", operatorId, null, Map.of("limit", limit == null ? 0 : limit), ip);
        return resp;
    }

    /** 三库一致性透传。 */
    public Map<String, Object> consistency() {
        try {
            return unwrap(client.consistency());
        } catch (com.travel.common.exception.BusinessException e) {
            throw e; // knowledge 业务码原样上抛（40404/40908/40010…）
        } catch (Exception e) {
            log.warn("[AdminAttraction] consistency 降级: {}", e.getMessage());
            throw new com.travel.common.exception.BusinessException(ErrorCode.EXTERNAL_API, "knowledge 服务不可用");
        }
    }

    private void audit(String action, Long operatorId, Long targetId, Object fields, String ip) {
        try {
            AdminOperationLog row = new AdminOperationLog();
            row.setAdminId(operatorId);
            row.setAction(action);
            row.setTargetType("ATTRACTION");
            row.setTargetId(targetId == null ? null : String.valueOf(targetId));
            row.setDetail(com.travel.common.util.JsonUtils.toJson(fields));
            row.setIp(ip);
            auditMapper.insert(row);
        } catch (Exception e) {
            log.warn("[AdminAttraction] 审计写入失败（不阻断主操作）: action={}, error={}",
                    action, e.getMessage());
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
