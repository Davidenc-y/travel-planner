package com.travel.domain.pipeline;
import com.travel.common.config.ChatIntent;
/** CJ-B3（CI 设计A阶段一）：八步统一上下文。不可变 record，wither 式拷贝。
 *  interruptSink=Guard/超时/取消(L-1 网关断连)统一中断出口汇合点（本批埋点，B6 注记）。
 *  R6：字段类型按 R5 终局表落形（嵌套 record 全限定名直引，编译就绪）。 */
public record ChatPipelineContext(
        Long userId, String sessionId, String clientMessageId, String message,
        ChatIntent intent,
        ChatMemoryStep.MemoryContext memory,
        String composedInput,
        RouteOutcome routeResult,            // R5：RouteResult/StreamRouteResult 二态标记接口
        ChatBudgetStep.BudgetContext budget,
        Runnable interruptSink, java.util.Map<String, Object> attributes) {
    public ChatPipelineContext {
        attributes = attributes == null ? java.util.Map.of() : java.util.Map.copyOf(attributes);
    }
    public ChatPipelineContext withIntent(ChatIntent v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, v, memory, composedInput, routeResult, budget, interruptSink, attributes); }
    public ChatPipelineContext withMemory(ChatMemoryStep.MemoryContext v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, v, composedInput, routeResult, budget, interruptSink, attributes); }
    public ChatPipelineContext withComposedInput(String v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, v, routeResult, budget, interruptSink, attributes); }
    public ChatPipelineContext withRouteResult(RouteOutcome v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, v, budget, interruptSink, attributes); }
    public ChatPipelineContext withBudget(ChatBudgetStep.BudgetContext v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, v, interruptSink, attributes); }
    public ChatPipelineContext withAttributes(java.util.Map<String, Object> v) { return new ChatPipelineContext(userId, sessionId, clientMessageId, message, intent, memory, composedInput, routeResult, budget, interruptSink, v == null ? java.util.Map.of() : java.util.Map.copyOf(v)); }
}
