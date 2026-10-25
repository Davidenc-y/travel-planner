package com.travel.gateway.sentinel;

import com.alibaba.csp.sentinel.adapter.spring.webflux.callback.WebFluxCallbackManager;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

/**
 * AM-1（GM-1）注册装配：把 {@link FriendlyBlockRequestHandler} 挂到 Sentinel webflux 适配器的
 * 阻断回调位（{@code SentinelBlockExceptionHandler} 运行时经 {@code getBlockHandler().handleRequest}
 * 调用——1.8.9 常量池实证），替换破损默认实现（NoSuchMethodError→500 化）。
 *
 * <p>幂等：{@code setBlockHandler} 为静态字段赋值（后者覆盖），@PostConstruct 每容器执行一次，
 * 重复装配/重复 set 无副作用。窄上下文适配：零 bean 依赖（静态 manager + 直接实例化），
 * 仅装配本类的窄测试上下文无需软化即可工作（ObjectProvider 软化先例针对的缺 bean 失败形态在此不存在）。</p>
 */
@Configuration
public class SentinelWebFluxConfig {

    @PostConstruct
    public void registerFriendlyBlockHandler() {
        WebFluxCallbackManager.setBlockHandler(new FriendlyBlockRequestHandler());
    }

    /** CB-4a：chat 流动态 sessionId 路径形态（ChatStreamGatewayController 实锚同形）。 */
    private static final java.util.regex.Pattern CHAT_STREAM_DYNAMIC_PATH =
            java.util.regex.Pattern.compile("^/api/v1/chat/sessions/[^/]+/messages/stream$");

    /** CB-4a：归一名（Nacos flow 规则 resource 用此名——附录 B 人工项；count=20 保守起点
     * 由校准后更新）。 */
    public static final String CHAT_STREAM_NORMALIZED = "/api/v1/chat/stream";

    /**
     * CB-4a：UrlCleaner 注册（{@code setBlockHandler} 同款 @PostConstruct 静态 manager 模式
     * ——Spring WebFlux 适配器形态=BiFunction&lt;exchange,url,cleaned&gt;）——把动态 sessionId
     * 流路径归一为 {@link #CHAT_STREAM_NORMALIZED}，让三条动态路径死规则收敛为单条归一名
     * 规则。归一仅影响 Sentinel 匹配面（业务路由零改）；非 chat 流路径原样返回。
     */
    @PostConstruct
    public void registerUrlCleaner() {
        WebFluxCallbackManager.setUrlCleaner((exchange, originalUrl) -> normalizeStreamUrl(originalUrl));
    }

    /** 路径归一（包内可见=单测直连；null/非匹配路径原样）。 */
    static String normalizeStreamUrl(String url) {
        if (url == null) {
            return null;
        }
        return CHAT_STREAM_DYNAMIC_PATH.matcher(url).replaceFirst(CHAT_STREAM_NORMALIZED);
    }
}
