package com.travel.domain.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;

/**
 * AK-2a：Knowledge 模块 Feign 客户端——服务名发现模式（E-61）。
 *
 * <p>与 {@link KnowledgeClient}（URL 直连）同契约（{@link KnowledgeServiceContract} 共享接口），
 * 差异仅传输寻址：<b>无 url 属性</b>——Feign 走服务名 {@code travel-knowledge} +
 * LoadBalancer（chat-domain pom 既有 spring-cloud-starter-loadbalancer），
 * 多实例部署时经 Nacos 实例列表负载均衡（E-60 审计窗验证）。</p>
 *
 * <p>E-61 灰度：{@code travel.knowledge.discovery-mode} 默认 false=URL 直连字节等价
 * （本 Client Bean 存在但不被注入，URL 模式代码路径零删除）；true=经
 * {@link KnowledgeClientSelector}（AK-2b）切换 @Primary。contextId 独立
 * （travel-knowledge-discovery）避免与直连 Client 的 FeignClientSpecification 冲突；
 * 服务名解析仍用 name=travel-knowledge。</p>
 *
 * <p>降级语义与直连共用：{@link KnowledgeDiscoveryClientFallbackFactory} 委托
 * {@link KnowledgeClientFallbackFactory} 共用失败体（显式失败禁 R.ok 伪装=P0⑦）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@FeignClient(name = "travel-knowledge", contextId = "travel-knowledge-discovery",
        configuration = KnowledgeClientConfig.class,
        fallbackFactory = KnowledgeDiscoveryClientFallbackFactory.class)
// AK 二审 AR-1：脱离 port 同 KnowledgeClient（双 primary 根因）；适配器见 KnowledgeClientSelector。
public interface KnowledgeDiscoveryClient extends KnowledgeServiceContract {
}

/**
 * AK-2a：发现模式 Client 降级工厂——委托 {@link KnowledgeClientFallbackFactory}
 * 共用失败体（同码 50301/同文案/同 WARN 日志语义）。
 */
@Slf4j
@Component
class KnowledgeDiscoveryClientFallbackFactory
        implements FallbackFactory<KnowledgeDiscoveryClient> {

    public KnowledgeDiscoveryClient create(Throwable cause) {
        log.warn("[KnowledgeFallback] knowledge（discovery 模式）调用降级: {}", cause.toString());
        return new KnowledgeClientFallbackFactory.KnowledgeUnavailableFallback();
    }
}
