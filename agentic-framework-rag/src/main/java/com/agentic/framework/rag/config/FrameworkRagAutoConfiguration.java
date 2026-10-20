package com.agentic.framework.rag.config;

import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.agentic.framework.rag.graph.GraphKernel;
import com.agentic.framework.rag.graph.GraphStorePort;

/**
 * 框架 RAG 装配（BE-6b 壳，BF-9 实质化，BG-3 条件化；E-68/E-70）。
 *
 * <p>Properties 通道：RagRetrievalProperties（{@code travel.rag.retrieval.*} 既有键绑定，
 * 键零触碰）注册迁至本类 @EnableConfigurationProperties（原 @Component 走 knowledge 扫描退役，
 * 载体字节等价）。零 service @Bean 维持：strategy/rerank/router/RagDispatcher SPI 实现滞留
 * knowledge 侧，本模块无上下文无关的可注册 bean（QueryExpander 族需 LLM/embedding 依赖——
 * 在无模型上下文的应用强注册=启动风险，knowledge 约束同源），@Component 消费面走各宿主扫描原样。</p>
 *
 * <p>类级条件由复合注解 {@link ConditionalOnAgenticRag} 统一承载（E-73）：类路径
 * RestHighLevelClient + {@code agentic.rag.enabled}（原 agentic.framework.rag 键自 BF-9
 * 引入以来全仓零引用，键面随 E-71 前缀方案统一为 agentic.rag，matchIfMissing 语义不变）。
 * BG-3 新增外观 Properties（三旧类禁删）+ 健康探针（ES 简化 ping+Milvus 披露面，
 * 嵌套装配仅 actuator 在类路径时注册，上下文无 ES 客户端 bean 报 unknown——零强依赖，
 * 不破坏无模型上下文安全约束）。</p>
 */
@AutoConfiguration
@ConditionalOnAgenticRag
@EnableConfigurationProperties(AgenticRagProperties.class)
public class FrameworkRagAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(GraphStorePort.class)
    @ConditionalOnProperty(prefix = "agentic.rag.graph", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public GraphKernel graphKernel(GraphStorePort storePort,
                                   com.agentic.framework.rag.config.AgenticRagProperties properties) {
        return new GraphKernel(storePort, properties);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(GraphKernel.class)
    @ConditionalOnProperty(prefix = "agentic.rag.graph", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public GraphKernelLifecycle graphKernelLifecycle(GraphKernel graphKernel,
                                                     AgenticRagProperties properties) {
        return new GraphKernelLifecycle(graphKernel, properties.getGraphRefreshCron());
    }

        /**
     * BO-audit1（2026-10-13）：嵌套 Properties Bean 化——@EnableConfigurationProperties 只注册外层
     * AgenticRagProperties，静态嵌套类不随之成 Bean；WebSearchProviderRegistry 注入
     * AgenticRagProperties$WebSearch 无候选（knowledge 起服崩，仅起服可检缺陷族 #6：模块测试
     * mock 上下文不装配宿主组合根）。桥接等价：travel.rag.web-search.* 旧键经 NamespaceBridge
     * 绑定到本 Bean 的字段（R4 绑定链）。
     */
    @Bean
    @ConditionalOnMissingBean
    public AgenticRagProperties.WebSearch ragWebSearchProperties(AgenticRagProperties props) {
        return props.getWebSearch();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class RagHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
        public AgenticRagHealthIndicator agenticRagHealthIndicator(ObjectProvider<RestHighLevelClient> esClientProvider) {
            return new AgenticRagHealthIndicator(esClientProvider);
        }
    }
}
