package com.agentic.framework.rag;

import com.agentic.framework.rag.retrieval.RagRetrievalProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 框架 RAG 装配（BE-6b 壳，BF-9 实质化；E-68/E-70）。
 *
 * <p>Properties 通道：RagRetrievalProperties（{@code travel.rag.retrieval.*} 既有键绑定，
 * 键零触碰）注册迁至本类 @EnableConfigurationProperties（原 @Component 走 knowledge 扫描退役，
 * 载体字节等价）。零 @Bean 维持：strategy/rerank/router/RagDispatcher SPI 实现滞留 knowledge 侧，
 * 本模块无上下文无关的可注册 bean（QueryExpander 族需 LLM/embedding 依赖——在无模型上下文的
 * 应用强注册=启动风险，knowledge 约束同源），@Component 消费面走各宿主扫描原样。</p>
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "agentic.framework.rag", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(RagRetrievalProperties.class)
public class FrameworkRagAutoConfiguration {
    // BF-9：E-68 实质化=Properties 通道（零 @Bean 原因盘点见类 Javadoc）
}
