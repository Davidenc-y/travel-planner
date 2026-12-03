package com.agentic.framework.rag.config;

import com.agentic.framework.rag.websearch.McpWebSearchAdapter;
import com.agentic.framework.rag.websearch.NoopWebSearchAdapter;
import com.agentic.framework.rag.websearch.TavilyQuotaManager;
import com.agentic.framework.rag.websearch.TavilyWebSearchAdapter;
import com.agentic.framework.rag.websearch.WebSearchFacade;
import com.agentic.framework.rag.websearch.WebSearchProviderRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * CM-E11：websearch 六件装配迁移（@Component→@Bean；独立 AutoConfig——websearch 族
 * 条件装配面集中承载）。声明序=Mcp/Tavily 面先于 Noop（@ConditionalOnMissingBean
 * (WebSearchPort.class) 于同类内按声明序评估=Noop 置尾兜底面）；Registry 经
 * ObjectProvider&lt;WebSearchPort&gt; 收集（语义=既有 List 注入收集同构，流式逐 bean 咨询）；
 * Facade @Primary 出口门面保持。bean 名由 WebSearchComponentSnapshotTest 快照锁定。
 */
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")  // CM-E12b：redis 面守卫（tavilyQuotaManager 构造面）
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "agentic.rag", name = "enabled", havingValue = "true", matchIfMissing = true) // CV-H2④：rag 总闸可配置关闭（缺省恒开语义保持）
@org.springframework.boot.context.properties.EnableConfigurationProperties(AgenticRagProperties.class)
@AutoConfiguration
public class FrameworkWebSearchAutoConfiguration {

    /** CM-E11 / CW-H3 P5：McpWebSearchAdapter（启用时 mcp-command 为空启动期 fail-fast ISE）。 */
    @Bean
    @ConditionalOnProperty(prefix = "agentic.rag.web-search", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean
    public McpWebSearchAdapter mcpWebSearchAdapter(AgenticRagProperties.WebSearch properties,
            org.springframework.core.env.Environment environment) {
        if (properties.getMcpCommand() == null || properties.getMcpCommand().isEmpty()) {
            throw new IllegalStateException(
                    "agentic.rag.web-search.enabled=true requires non-empty mcp-command");
        }
        return new McpWebSearchAdapter(properties, environment);
    }

    /** CM-E11：TavilyQuotaManager（redis+ns 派生面）。 */
    @Bean
    @ConditionalOnMissingBean
    public TavilyQuotaManager tavilyQuotaManager(
            org.springframework.data.redis.core.StringRedisTemplate redis,
            org.springframework.core.env.Environment environment,
            AgenticRagProperties properties) {
        return new TavilyQuotaManager(redis, environment, properties);
    }

    /** CM-E11：TavilyWebSearchAdapter（依赖 quotaManager+metrics）。 */
    @Bean
    @ConditionalOnMissingBean
    public TavilyWebSearchAdapter tavilyWebSearchAdapter(AgenticRagProperties.WebSearch properties,
            TavilyQuotaManager quotaManager, com.agentic.framework.rag.support.metrics.RagRoutingMetrics metrics) {
        return new TavilyWebSearchAdapter(properties, quotaManager, metrics);
    }

    /** CM-E11：WebSearchProviderRegistry（ObjectProvider 收集语义=既有 List 注入收集同构）。 */
    @Bean
    @ConditionalOnMissingBean
    public WebSearchProviderRegistry webSearchProviderRegistry(AgenticRagProperties.WebSearch properties,
            ObjectProvider<com.agentic.framework.rag.websearch.WebSearchPort> ports) {
        return new WebSearchProviderRegistry(properties, ports);
    }

    /** CM-E11：WebSearchFacade（@Primary 出口门面保持）。 */
    @Bean
    @Primary
    @ConditionalOnMissingBean(WebSearchFacade.class)
    public WebSearchFacade webSearchFacade(WebSearchProviderRegistry registry) {
        return new WebSearchFacade(registry);
    }

    /** CM-E11：NoopWebSearchAdapter（置尾——@ConditionalOnMissingBean(WebSearchPort.class)
     *  全缺时在册兜底；声明序在同族 @Bean 之后=条件可见面）。 */
    @Bean
    @ConditionalOnMissingBean(com.agentic.framework.rag.websearch.WebSearchPort.class)
    public NoopWebSearchAdapter noopWebSearchAdapter() {
        return new NoopWebSearchAdapter();
    }
}
