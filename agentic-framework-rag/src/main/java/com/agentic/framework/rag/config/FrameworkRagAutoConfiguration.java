package com.agentic.framework.rag.config;

import com.agentic.framework.rag.retrieval.RagRetrievalProperties;
import org.elasticsearch.client.RestHighLevelClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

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
@EnableConfigurationProperties({RagRetrievalProperties.class, AgenticRagProperties.class})
public class FrameworkRagAutoConfiguration {

    /**
     * 健康探针嵌套装配：仅当 actuator 在类路径时注册；ES 客户端经 ObjectProvider 软依赖
     * （无 bean=unknown 不启动失败），BG-3 修订的简化探针形态（见 AgenticRagHealthIndicator）。
     */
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
