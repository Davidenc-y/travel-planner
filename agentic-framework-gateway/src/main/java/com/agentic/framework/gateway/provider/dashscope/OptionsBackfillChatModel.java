package com.agentic.framework.gateway.provider.dashscope;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * audit(BX-2 续)：DashScope 缺省回填装饰器。
 *
 * <p>SDK DashScopeChatModel.createRequest 对 runtime options 整体接管不与 defaultOptions
 * 合并（字节码 :40 checkcast 实锚；runtime 在场即丢 default 的 multiModel/enableThinking，
 * agent 图路径恒带 options → qwen3.8 系必 400 "url error"，实弹复现）。本装饰器在
 * call/stream 入口对 DashScopeChatOptions 形态的 runtime options 做 ModelOptionsUtils.merge
 * （runtime 非空字段优先，defaults 回填空缺），null-runtime 路径零扰动（SDK 本就用
 * defaultOptions）。仅当描述符声明 multiModel/enableThinking 时由工厂包裹。</p>
 *
 * <p>BY-4c（R2-4/R7-1 披露在册）：①filter-400 根因链=通用 options 转换丢 toolCallbacks →
 * SDK 工具链重建 options 形态 → multiModel 丢失（qwen3.8 系 url error）——已直拷修复；
 * ②原位变异残余接受：backfillDashScope 对 DashScope 形态 runtime 原位 set 两 per-model
 * 字段——现实路径 Prompt options 皆 per-request 构建无跨模型共享实例（agent-D 实证），
 * 不加防御性拷贝（避免每请求克隆开销）；③装饰器未转发 ToolCallingChatModel 接口：
 * 下游 instanceof 能力探测对被包模型窄化——现路径（filter 节点 DefaultToolCalling 形态）
 * 实弹通过。</p>
 */
public class OptionsBackfillChatModel implements ChatModel {

    private final ChatModel delegate;
    private final DashScopeChatOptions defaults;

    public OptionsBackfillChatModel(ChatModel delegate, DashScopeChatOptions defaults) {
        this.delegate = delegate;
        this.defaults = defaults;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return delegate.call(backfill(prompt));
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return delegate.stream(backfill(prompt));
    }

    private Prompt backfill(Prompt prompt) {
        if (prompt.getOptions() instanceof DashScopeChatOptions runtime) {
            backfillDashScope(runtime);
            return prompt;
        }
        if (prompt.getOptions() instanceof org.springframework.ai.model.tool.DefaultToolCallingChatOptions generic
                && (defaults.getMultiModel() != null || defaults.getEnableThinking() != null)) {
            // 通用 options 形态（agent 工具调用面，filter 节点实证）：SDK createRequest 对 Prompt
            // options checkcast DashScopeChatOptions——显式转换并保住 per-model 两字段
            DashScopeChatOptions converted = new DashScopeChatOptions();
            converted.setModel(generic.getModel());
            converted.setTemperature(generic.getTemperature());
            converted.setMaxTokens(generic.getMaxTokens());
            converted.setTopP(generic.getTopP());
            // BY-4c（R2-4 升级）：工具面直拷——filter-400 根因链=转换丢 toolCallbacks → SDK 工具链
            // 重建 options 形态 → multiModel 丢失（qwen3.8 系 url error）。javap 实锚
            // DashScopeChatOptions 实现两 setter，直拷后 SDK 按 callback 引用解析（toolNames 兜底保留）
            converted.setToolCallbacks(generic.getToolCallbacks());
            converted.setToolContext(generic.getToolContext());
            converted.setToolNames(generic.getToolNames());
            converted.setInternalToolExecutionEnabled(generic.getInternalToolExecutionEnabled());
            // BY-4c：采样面补拷（javap 双侧落表）——topK 同型直拷；stopSequences→setStop(List<Object>)
            // （DashScope stop 即停止序列，锚等价）；frequencyPenalty/presencePenalty 无 SDK 对应
            // setter（仅 repetitionPenalty 异义，禁映射）——不拷贝，映射表在册
            converted.setTopK(generic.getTopK());
            if (generic.getStopSequences() != null && !generic.getStopSequences().isEmpty()) {
                converted.setStop(new java.util.ArrayList<>(generic.getStopSequences()));
            }
            backfillDashScope(converted);
            return new Prompt(prompt.getInstructions(), converted);
        }
        return prompt;
    }

    /** 字段级回填（builder 缺省把 Boolean 初始化为 false 非 null，空值判定不可行；两字段为 per-model 属性，请求级不应覆盖）。 */
    private void backfillDashScope(DashScopeChatOptions runtime) {
        if (defaults.getMultiModel() != null) {
            runtime.setMultiModel(defaults.getMultiModel());
        }
        if (defaults.getEnableThinking() != null) {
            runtime.setEnableThinking(defaults.getEnableThinking());
        }
    }
}
