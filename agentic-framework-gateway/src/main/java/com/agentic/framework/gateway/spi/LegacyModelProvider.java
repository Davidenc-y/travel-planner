package com.agentic.framework.gateway.spi;

import org.springframework.ai.chat.model.ChatModel;

import java.util.List;

/**
 * CV-H1①：legacy 回退模型厂商适配 SPI（框架只留接口与注册——厂商键链/模型构造全数
 * 业务侧承载，TravelKey 中立化收口）。
 *
 * <p>实现方（业务宿主，如 travel-chat-domain 的 DashScope 实现）：
 * ①{@link #type()}=厂商标识；②{@link #resolveApiKeyCandidates()}=键链候选名清单
 * （CE-E2② 语义：validateOrThrow fail-fast 承载键缺失拦截）；③{@link #buildModel(...)}
 * =模型构造（原 LegacyModelFallbackConfig.buildModel 迁出面）。</p>
 */
public interface LegacyModelProvider {

    /** 厂商标识（如 dashscope）。 */
    String type();

    /** 键链候选名清单（env/yml 键名，观测与取证面；拦截语义=validateOrThrow）。 */
    List<String> resolveApiKeyCandidates();

    /** 键链校验（CE-E2②：回退激活时键缺失=明确报错，替代"必然 401 的 bean"）。 */
    void validateOrThrow();

    /**
     * legacy 回退模型构造（multiModel=multimodal 端点判定结果，CJ-C6 配置门语义由框架传入）。
     */
    ChatModel buildModel(String modelName, double temperature, int maxTokens,
                         double topP, long timeoutSeconds, boolean multimodal);
}
