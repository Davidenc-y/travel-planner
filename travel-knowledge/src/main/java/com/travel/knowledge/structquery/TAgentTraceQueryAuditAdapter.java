package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.exec.QueryAuditPort;
import com.agentic.framework.structquery.model.StructQueryResult;
import com.agentic.framework.structquery.model.StructQuerySpec;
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
 * <p>定位键 threadId=structquery:{schema}:{specHash}（sessionId/requestId 双填）；
 * content=spec 结构摘要（predicates 计数+sort 字段——E-170 精神：禁 query 原文词面入库）；
 * tokens=0（检索面无 LLM 消耗）；rows→outputLength。Mapper 缺位（MapperScan 未覆盖面）
 * =静默跳过=audit 面零行为回退。</p>
 */
@Slf4j
@Component
public class TAgentTraceQueryAuditAdapter implements QueryAuditPort {

    @Autowired(required = false)
    private AgentTraceMapper agentTraceMapper;

    @Override
    public void audit(StructQuerySpec spec, StructQueryResult result, long costMs) {
        if (agentTraceMapper == null) {
            return; // optional 注入缺位=审计面静默（不阻断检索主流程）
        }
        try {
            AgentTrace t = new AgentTrace();
            String schema = "attraction"; // 单 active schema 语义（YmlSchemaCatalog 单例面）
            String specHash = Integer.toHexString(java.util.Objects.hash(
                    spec == null ? null : spec.predicates(),
                    spec == null ? null : spec.sortBy(),
                    spec == null ? null : spec.topN()));
            String threadId = "structquery:" + schema + ":" + specHash;
            t.setSessionId(threadId);
            t.setRequestId(threadId);
            t.setTraceType("structquery");
            t.setEndpoint("structquery");
            t.setCallPath("structquery");
            t.setInputSummary("predicates="
                    + (spec == null || spec.predicates() == null ? 0 : spec.predicates().size())
                    + ",sortBy=" + (spec == null || spec.sortBy() == null ? "none" : spec.sortBy())
                    + ",costMs=" + costMs);
            t.setOutputLength(result == null || result.rows() == null ? 0 : result.rows().size());
            t.setStartTime(LocalDateTime.now());
            t.setEndTime(LocalDateTime.now());
            t.setCreatedAt(LocalDateTime.now());
            agentTraceMapper.insert(t); // 泛型 insert(T)（修订⑤② BaseMapper 面实证）
        } catch (Exception e) {
            log.warn("[StructQueryAudit] t_agent_trace 落库失败（best-effort 降级）: error={}", e.getMessage());
        }
    }
}
