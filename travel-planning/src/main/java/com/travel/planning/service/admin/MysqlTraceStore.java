package com.travel.planning.service.admin;

import com.agentic.framework.trace.spi.TraceSpan;
import com.agentic.framework.trace.spi.TraceStore;
import com.travel.common.entity.trace.AgentTrace;
import com.travel.common.repository.AgentTraceMapper;
import com.travel.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * MySQL 追溯存储（BK-5b R19：自 agentic-framework-trace 迁 planning 持久化包；
 * TraceStore 契约升格 save(TraceSpan)——span→AgentTrace 实体映射自采集器 end() 逐字下沉，
 * AgentTrace/AgentTraceMapper 留 travel-common，planning 消费面不变）。
 */
@Slf4j
public class MysqlTraceStore implements TraceStore {

    private final AgentTraceMapper agentTraceMapper;

    public MysqlTraceStore(AgentTraceMapper agentTraceMapper) {
        this.agentTraceMapper = agentTraceMapper;
    }

    @Override
    public void save(TraceSpan span) {
        try {
            agentTraceMapper.insert(toRow(span));
        } catch (Exception e) {
            log.warn("[AgentTrace] 落库失败（降级日志）: requestId={}, error={}",
                    span.getRequestId(), e.getMessage());
        }
    }

    /** BW-5③：span→实体映射（自 save 逐字下沉，行为零变）。 */
    AgentTrace toRow(TraceSpan span) {   // 包级=测试缝（CX-B5 MysqlTraceStoreMappingTest）
        AgentTrace t = new AgentTrace();
        t.setRequestId(span.getRequestId());
        t.setStartTime(span.getStartTime());
        t.setEndTime(span.getEndTime());
        t.setDurationMs(span.getDurationMs());
        t.setTraceType(span.getTraceType());
        t.setEndpoint(span.getEndpoint());
        t.setUserId(span.getUserId());
        t.setSessionId(span.getSessionId());
        t.setOutputLength(span.getOutputLength());
        t.setTokenTotal(safeInt(span.getTotalTokens()));
        t.setTokenPrompt(safeInt(span.getPromptTokens()));
        t.setTokenCompletion(safeInt(span.getCompletionTokens()));
        // CX-B5：三字段落库（按列宽截断；null 原样=MyBatis-Plus NOT_NULL 策略不出现在 insert 列表）
        t.setBudgetIntent(cut(span.getBudgetIntent(), 32));
        t.setDegradedReason(cut(span.getDegradedReason(), 64));
        t.setStructQueryShadow(cut(span.getStructQueryShadow(), 256));
        // CY-D6：通用观测属性 JSON 落库（空=不落；列=DDL-W0B w0_4）
        t.setAttributes(span.getAttributes() == null || span.getAttributes().isEmpty()
                ? null : JsonUtils.toJson(span.getAttributes()));
        List<String> path = new ArrayList<>(span.getPath());
        // M9-4/M9-3：观测扩展字段编码进 callPath JSON（不新增 DB 列，后端日志/DB 可查）
        if (span.getChatConflictViolations() != null) {
            path.add("chatConflictViolations=" + span.getChatConflictViolations());
        }
        if (span.getGraphFlowWarnings() != null) {
            path.add("graphFlowWarnings=" + span.getGraphFlowWarnings());
        }
        // M27（S5/E3 观测支撑）：焦点判定与隔离生效编码进 callPath（观测期达标量化数据源）
        if (span.getFocusKind() != null) {
            path.add("focus=" + span.getFocusKind());
        }
        if (Boolean.TRUE.equals(span.getDetourSkipped())) {
            path.add("detourSkip=true");
        }
        t.setCallPath(path.isEmpty() ? null : JsonUtils.toJson(path));
        // M8-2：引用校验与降级观测字段（null 不覆盖）
        if (span.getGroundingRate() != null) {
            t.setGroundingRate(span.getGroundingRate());
        }
        if (span.getGroundingUnmatched() != null) {
            t.setGroundingUnmatched(span.getGroundingUnmatched());
        }
        // M8-6：REFINE 保留性观测字段（null 不覆盖）
        if (span.getRetentionRate() != null) {
            t.setRetentionRate(span.getRetentionRate());
        }
        if (span.getRetentionLost() != null) {
            t.setRetentionLost(span.getRetentionLost());
        }
        // S-B6a：Span 树透传（采集端已并入 span）
        t.setSpans(span.getSpansJson());
        // S-B7/T-3a：首 token 耗时（快照值优先、通道兜底已在采集端并入）
        t.setTtftMs(span.getTtftMs());
        t.setModelName(span.getModelName());
        t.setStatus(span.getStatus());
        t.setErrorMsg(span.getErrorMsg());
        return t;
    }

    /** BW-5③：批量落库（MyBatis-Plus Db.saveBatch；非宿主环境回退逐条，隔离面不变）。 */
    @Override
    public void saveBatch(java.util.List<TraceSpan> spans) {
        try {
            java.util.List<AgentTrace> rows = new ArrayList<>(spans.size());
            for (TraceSpan sp : spans) {
                rows.add(toRow(sp));
            }
            com.baomidou.mybatisplus.extension.toolkit.Db.saveBatch(rows);
            return;
        } catch (Exception e) {
            log.debug("[MysqlTraceStore] 批量落库不可用（回退逐条）: {}", e.getMessage());
        }
        for (TraceSpan sp : spans) {
            save(sp);
        }
    }

    /** CX-B5：按列宽截断（超长会让整行 insert 失败=丢一整条 trace）。 */
    private static String cut(String s, int max) {
        return (s == null || s.length() <= max) ? s : s.substring(0, max);
    }

    private static int safeInt(long v) {
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }
}
