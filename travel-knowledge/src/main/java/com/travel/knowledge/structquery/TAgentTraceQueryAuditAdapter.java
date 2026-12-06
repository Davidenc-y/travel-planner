package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.exec.QueryAuditPort;
import com.agentic.framework.structquery.exec.QueryAuditRecord;
import com.travel.common.entity.trace.AgentTrace;
import com.travel.common.repository.AgentTraceMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * CO-D2：QueryAuditPort 业务适配——写既有 t_agent_trace（travel-common AgentTraceMapper
 * 单一 Mapper；KnowledgeTraceRecorder 同款 insert+best-effort try-catch WARN 形态）；
 * 零 DDL（init_mysql.sql:296 既有表）。
 *
 * <p>CV-C5（op5）：record 面全路径落库——status 直达 status 列；attrs（inputSummary）含
 * entity/specSummary/counts/bindings 计数/costMs/rejectReason/userId；**不含问句原文与
 * 谓词值原文**（specSummary=`字段:OP:值类型` 结构摘要面，bindings 仅计数=防 PII 落 trace）。
 * 定位键 threadId=structquery:{entity}:{status+specHash}；tokens=0（检索面无 LLM 消耗）；
 * rows→outputLength。Mapper 缺位（MapperScan 未覆盖面）=静默跳过=audit 面零行为回退。
 * 旧签名 audit(spec,result,cost) 由接口 default 委托面承接（本类不再实现）。</p>
 */
@Slf4j
@Component
public class TAgentTraceQueryAuditAdapter implements QueryAuditPort {

    @Autowired(required = false)
    private AgentTraceMapper agentTraceMapper;

    @Override
    public void audit(QueryAuditRecord record) {
        if (agentTraceMapper == null || record == null) {
            return; // optional 注入缺位=审计面静默（不阻断检索主流程）
        }
        try {
            // CX-C5：entity 不兜底 attraction（空时=unknown）
            String entity = record.entity() == null || record.entity().isBlank()
                    ? "unknown" : record.entity();
            // CX-C5：sessionId/requestId=record.requestId()（空时回退旧 hash 形态）
            String threadId = record.requestId() != null && !record.requestId().isBlank()
                    ? record.requestId()
                    : "structquery:" + entity + ":"
                    + Integer.toHexString(java.util.Objects.hash(record.specSummary(), record.status()));
            AgentTrace t = new AgentTrace();
            t.setSessionId(threadId);
            t.setRequestId(threadId);
            // CX-C5 审计修正：userId 落 AgentTrace.userId 列（原只拼进 inputSummary 文本，按用户检索审计不可行）
            t.setUserId(parseUserId(record.userId()));
            t.setTraceType("structquery");
            t.setEndpoint("structquery");
            t.setCallPath("structquery");
            t.setStatus(record.status()); // CV-C5：审计状态直达 status 列
            // E-170/CV-C5 op5：结构摘要面入库（禁问句原文与谓词值原文）
            t.setInputSummary("entity=" + entity
                    + ",spec=" + record.specSummary()
                    + ",counts=" + record.beforeCount() + "/" + record.afterCount()
                    + "/" + record.unknownCount()
                    + ",bindings=" + (record.bindings() == null ? 0 : record.bindings().size())
                    + ",costMs=" + record.costMs()
                    + (record.rejectReason() == null ? "" : ",reject=" + record.rejectReason())
                    + (record.userId() == null ? "" : ",userId=" + record.userId()));
            t.setOutputLength(record.afterCount());
            t.setStartTime(LocalDateTime.now());
            t.setEndTime(LocalDateTime.now());
            t.setCreatedAt(LocalDateTime.now());
            agentTraceMapper.insert(t); // 泛型 insert(T)（修订⑤② BaseMapper 面实证）
        } catch (Exception e) {
            log.warn("[StructQueryAudit] t_agent_trace 落库失败（best-effort 降级）: error={}", e.getMessage());
        }
    }
    /** 审计主体 userId：可解析为 Long 才落列（匿名/非数字标识=留空，不臆造）。 */
    static Long parseUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(userId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
