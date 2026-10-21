package com.travel.domain.service.support;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * BX-1c（F-2 清偿）：子代理节点输出的模型异常文本降级过滤。
 *
 * <p>根因：spring-ai-alibaba 1.1.2.0 AgentLlmNode 在 ModelCallHandler 内部
 * catch-先于拦截器把异常吞成 AssistantMessage("Exception: " + msg)（E-120），
 * 该文本经 SupervisorResponseSupport 拼入终答并持久化、复入后续轮历史。
 * 本过滤器在组装终点按文本形态识别并替换为降级占位符；BU-2 语义="空结构降级，
 * 原始异常文本零入库"。</p>
 *
 * <p>接线（修订 R1-3）：SupervisorResponseSupport 为静态工具类——本类以 @Component
 * 注册，经新增静态过载 buildFinalResponse(state, UnaryOperator&lt;String&gt;) 由
 * SupervisorGraphExecutor/SupervisorStreamExecutor 注入并传 filter::filter；
 * 原单参过载=恒等委托，测试锚零破坏。开关 false=恒等直通（旧行为，原始异常
 * 文本会入库复入历史）。</p>
 */
@Component
public class NodeOutputDegradeFilter {

    private static final String DEGRADED_PLACEHOLDER = "(模型暂时不可用，本节内容已降级省略)";

    @Value("${travel.chat.degrade.exception-output-filter.enabled:true}")
    private boolean enabled;

    /**
     * @param section 节点输出原文（可能为 null）
     * @return 过滤后文本；开关关闭或未命中时原样返回
     */
    public String filter(String section) {
        if (!enabled || section == null || section.isBlank()) {
            return section;
        }
        if (startsWithException(section) || containsExceptionLine(section)) {
            return DEGRADED_PLACEHOLDER;
        }
        return section;
    }

    private boolean startsWithException(String s) {
        return s.startsWith("Exception: ");
    }

    private boolean containsExceptionLine(String s) {
        int idx = s.indexOf("Exception: ");
        return idx >= 0 && (idx == 0 || s.charAt(idx - 1) == '\n' || s.charAt(idx - 1) == '\r');
    }
}
