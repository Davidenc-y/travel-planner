package com.agentic.framework.rag.config;

import com.agentic.framework.rag.support.cache.QueryCoalescer;
import com.agentic.framework.rag.support.cache.QueryTtlCache;
import com.agentic.framework.rag.support.cache.QueryVectorCache;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import com.agentic.framework.rag.support.misc.HedgeInFlightRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * CM-E10：rag 基础五件装配迁移（@Component→@Bean；独立 AutoConfig——
 * FrameworkRagAutoConfiguration 的"无模型上下文强注册=启动风险"约束语义不碰，
 * 本五件=无模型依赖的基础支撑面，imports 注册=knowledge/planning 双宿主等价供给）。
 * bean 名（ragRoutingMetrics/queryCoalescer/queryVectorCache/queryTtlCache/
 * hedgeInFlightRegistry）与 singleton 作用域与组件扫描面逐字节等价，
 * 由 RagSupportComponentSnapshotTest 快照锁定。
 */
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")  // CM-E12b：micrometer 面守卫（RagRoutingMetrics 注册面）
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "agentic.rag", name = "enabled", havingValue = "true", matchIfMissing = true) // CV-H2④：rag 总闸可配置关闭（缺省恒开语义保持）
@org.springframework.boot.autoconfigure.AutoConfigureAfter(
        com.agentic.framework.rag.config.FrameworkRagAutoConfiguration.class) // CX-H1 op5：ECP 单点化
@AutoConfiguration
public class FrameworkRagSupportAutoConfiguration {

    /** CM-E10：RagRoutingMetrics（MeterRegistry=micrometer autoconfig 供给）。 */
    @Bean
    @ConditionalOnMissingBean
    public RagRoutingMetrics ragRoutingMetrics(io.micrometer.core.instrument.MeterRegistry registry) {
        return new RagRoutingMetrics(registry);
    }

    /** CM-E10：QueryCoalescer（properties 面）。 */
    @Bean
    @ConditionalOnMissingBean
    public QueryCoalescer queryCoalescer(AgenticRagProperties properties) {
        return new QueryCoalescer(properties);
    }

    /** CM-E10：QueryVectorCache（metrics+properties 面）。 */
    @Bean
    @ConditionalOnMissingBean
    public QueryVectorCache queryVectorCache(RagRoutingMetrics metrics, AgenticRagProperties properties) {
        return new QueryVectorCache(metrics, properties);
    }

    /** CM-E10：QueryTtlCache（properties 面；CM-C1 invalidateAll 共存）。 */
    @Bean
    @ConditionalOnMissingBean
    public QueryTtlCache<?> queryTtlCache(AgenticRagProperties properties) {
        return new QueryTtlCache(properties);
    }

    /** CM-E10：HedgeInFlightRegistry&lt;T extends RetrievedDoc&gt; 装配（泛型定界注明——E-98 注释形态规范）。 */
    @Bean
    @ConditionalOnMissingBean
    public HedgeInFlightRegistry<?> hedgeInFlightRegistry() {
        return new HedgeInFlightRegistry<>();
    }
}
