package com.agentic.framework.gateway.core;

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
 */
class OptionsBackfillChatModel implements ChatModel {

    private final ChatModel delegate;
    private final DashScopeChatOptions defaults;

    OptionsBackfillChatModel(ChatModel delegate, DashScopeChatOptions defaults) {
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
            // 工具面：SDK 侧 FunctionTool 形态与通用 ToolCallback 不同构——此处仅保
            // toolNames（SDK 按 name 解析注册表工具），callbacks 由 SDK 经 ChatClient 链自理
            converted.setToolNames(generic.getToolNames());
            converted.setInternalToolExecutionEnabled(generic.getInternalToolExecutionEnabled());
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
