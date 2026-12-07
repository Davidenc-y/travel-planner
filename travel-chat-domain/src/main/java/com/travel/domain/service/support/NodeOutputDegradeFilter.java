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
public class NodeOutputDegradeFilter implements com.agentic.framework.core.content.SectionFilter {

    /** CL-B4/E-169：占位文案唯一常量源=DegradeMarkers（本类原字面量已删）。 */
    private static final String DEGRADED_PLACEHOLDER =
            com.travel.domain.agent.support.DegradeMarkers.DEGRADED_PLACEHOLDER;

    /** BY-4f：行首异常行正则——类名前缀形态（GatewayException:/HttpServerErrorException:/Error:
     * 及 FQCN 简名/包名形态）与原裸 "Exception: " 同式；[\p{Zs}\t ]* 容忍全角空格等
     * 行首缩进。CA-1b 三形态补齐：全角冒号 [：:]；行尾/EOF 零宽前瞻 (?=[ \t\r\n]|\Z)
     * 取代可选消费类（零消费零放宽，R3-2）。 */
    private static final java.util.regex.Pattern EXCEPTION_LINE =
            java.util.regex.Pattern.compile("(?m)^[\\p{Zs}\\t ]*(?:[\\w.$]*(?:Exception|Error))[：:](?=[ \\t\\r\\n]|\\Z)");

    /** CA-1b：堆栈链行（Caused by/Suppressed）与主正则计入同一计数器（n>=2 规则不变）。 */
    private static final java.util.regex.Pattern STACK_CHAIN_LINE =
            java.util.regex.Pattern.compile("(?m)^[\\p{Zs}\\t ]*(?:Caused by|Suppressed)[：:]");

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
        // BZ-1c（R4-7）：围栏段不再整段豁免（BY-4f 原判被围栏内栈转储穿透）——
        // 计数围栏内 EXCEPTION_LINE 命中数 n：n>=2=真实降级面（RateLimitDegradeInterceptor
        // 栈转储必多行）→整段降级占位；n<=1=教学示例孤立单行（BY-4f 初衷）→保留
        // CA-1b：STACK_CHAIN_LINE（Caused by/Suppressed）计入同一 n；R5-1 收紧披露=
        // 教学文本引用完整堆栈（Exception+Caused by 两行）将命中 n=2 被降级，
        // 属"真实堆栈特征优先"既定取向（披露在案）。段中围栏（非 startsWith 开头）
        // 维持现状走非围栏分支（BY-4f 边界，误伤反向面大于收益，附录 A 披露）。
        if (section.startsWith("```")) {
            int hits = countMatches(EXCEPTION_LINE, section) + countMatches(STACK_CHAIN_LINE, section);
            if (hits < 2) {
                return section;
            }
            noteModelFailure(section);
            com.travel.domain.agent.support.DegradeMarkers.markModelDegraded();
            return DEGRADED_PLACEHOLDER;
        }
        if (EXCEPTION_LINE.matcher(section).find()) {
            // CX 实弹修正（2026-12-07）：替换发生=本轮有模型调用失败——trace 记 DEGRADED:MODEL_UNAVAILABLE
            // （此前部分/全部子代理失败仍记 SUCCESS，看板成功率失真）
            noteModelFailure(section);
            com.travel.domain.agent.support.DegradeMarkers.markModelDegraded();
            return DEGRADED_PLACEHOLDER;
        }
        return section;
    }

    /** CX 实弹修正（2026-12-07）：被吞异常文本里识别到供应商欠费特征（400+Arrearage）→ 记入本轮失败特征码
     *  （后处理链全段降级时据此上抛 40303，用户面得到"充值"指引）；无 trace 上下文=无从关联，不记。 */
    private static void noteModelFailure(String section) {
        String code = modelFailureCode(section);
        if (code == null || !com.agentic.framework.trace.core.TraceContext.active()) {
            return;
        }
        com.travel.domain.agent.support.DegradeMarkers.recordModelFailure(
                code, com.agentic.framework.trace.core.TraceContext.current().requestId);
    }

    /** CX 实弹修正（2026-12-07）：被吞的模型调用异常文本 → 失败特征码（欠费 / 预算窗用尽 / 供应商限流）；
     *  都不是=null。包级可见=单测直连。 */
    static String modelFailureCode(String section) {
        if (section == null || section.isBlank()) {
            return null;
        }
        String lower = section.toLowerCase();
        if (ModelQuotaExceptionSupport.isProviderArrearage(400, lower)) {
            return com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_ARREARAGE;
        }
        if (lower.contains("llmbudgetexceededexception") || lower.contains("token budget exceeded")) {
            return com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_BUDGET;
        }
        if (lower.contains("throttling") || lower.contains("too many requests") || lower.contains("429 - ")) {
            return com.travel.domain.agent.support.DegradeMarkers.MODEL_FAILURE_RATE_LIMITED;
        }
        return null;
    }

    private static int countMatches(java.util.regex.Pattern pattern, String section) {
        java.util.regex.Matcher m = pattern.matcher(section);
        int hits = 0;
        while (m.find()) {
            hits++;
        }
        return hits;
    }
}
