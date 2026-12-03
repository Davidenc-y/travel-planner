package com.agentic.framework.gateway.spi;

import com.agentic.framework.gateway.core.ModelDescriptor;
import org.springframework.ai.chat.model.ChatModel;

/**
 * CW-H5a：ChatModel 供应商端口——新增厂商=新增实现 + ServiceLoader 记录，框架主链零改动。
 */
public interface ChatModelProvider {

    /** 支持的 provider 类型（与 ModelDescriptor.provider 对应，如 DASHSCOPE_NATIVE / OPENAI_COMPATIBLE）。 */
    String type();

    boolean supports(ModelDescriptor descriptor);

    ChatModel create(ModelDescriptor descriptor, String apiKey);

    /**
     * CW 审计修复（恢复 F24 HTTP 超时注入）：携带全局默认超时秒数（per-model timeoutSeconds 优先）。
     * 缺省实现委托两参重载以保持外部 SPI 实现源码兼容。
     */
    default ChatModel create(ModelDescriptor descriptor, String apiKey, int defaultTimeoutSeconds) {
        return create(descriptor, apiKey);
    }
}
