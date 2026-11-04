package com.travel.domain.pipeline;
import com.travel.common.config.ChatIntent;
/** CJ-B3（CI 设计A阶段一）：八步统一上下文。不可变 record，wither 式拷贝。
 *  interruptSink=Guard/超时/取消(L-1 网关断连)统一中断出口汇合点（本批埋点，B6 注记）。
 *  R6：字段类型按 R5 终局表落形（嵌套 record 全限定名直引，编译就绪）。
 *  CK-B2a（K-15 Budget 扩展字段清偿）：增 anchorIds/anchorSection/preferenceSection/
 *  querySuffix 四扩展字段——ChatService 高级场景入参经 ctx 承载（编排器 phase 化后
 *  Budget 步读 ctx 调十参面）。compact 构造器归一：anchorIds null→List.of()、三字符串
 *  null→""（=六参基面既有默认逐字节，等价律引用 OrderEquivalenceTest）。 */
public record ChatPipelineContext(
        Long userId, String sessionId, String clientMessageId, String message,
        ChatIntent intent,
        ChatMemoryStep.MemoryContext memory,
        String composedInput,
        RouteOutcome routeResult,            // R5：RouteResult/StreamRouteResult 二态标记接口
        ChatBudgetStep.BudgetContext budget,
        Runnable interruptSink, java.util.Map<String, Object> attributes,
        java.util.List<Long> anchorIds, String anchorSection,
        String preferenceSection, String querySuffix) {
    public ChatPipelineContext {
        attributes = attributes == null ? java.util.Map.of() : java.util.Map.copyOf(attributes);
        anchorIds = anchorIds == null ? java.util.List.of() : anchorIds; // CK-B2a
        anchorSection = anchorSection == null ? "" : anchorSection; // CK-B2a：=六参基面 ""
        preferenceSection = preferenceSection == null ? "" : preferenceSection; // CK-B2a
        querySuffix = querySuffix == null ? "" : querySuffix; // CK-B2a
    }
    public ChatPipelineContext withIntent(ChatIntent v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, v, memory, composedInput, routeResult, budget, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withMemory(ChatMemoryStep.MemoryContext v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, v, composedInput, routeResult, budget, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withComposedInput(String v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, v, routeResult, budget, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withRouteResult(RouteOutcome v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, v, budget, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withBudget(ChatBudgetStep.BudgetContext v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, v, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withAttributes(java.util.Map<String, Object> v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, v == null ? java.util.Map.of() : java.util.Map.copyOf(v), anchorIds, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withAnchorIds(java.util.List<Long> v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, attributes, v, anchorSection, preferenceSection, querySuffix); }
    public ChatPipelineContext withAnchorSection(String v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, attributes, anchorIds, v, preferenceSection, querySuffix); }
    public ChatPipelineContext withPreferenceSection(String v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, attributes, anchorIds, anchorSection, v, querySuffix); }
    public ChatPipelineContext withQuerySuffix(String v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, attributes, anchorIds, anchorSection, preferenceSection, v); }
}
