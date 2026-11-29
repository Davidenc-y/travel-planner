package com.travel.knowledge.rag.config;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * M8-9e：检索层配置（对应 yml {@code travel.rag.retrieval.*}，既有键零触碰）。
 *
 * <p>步骤 1：city 从“只过滤”升级为“过滤 + 参与评分”，修复名称/描述不含查询词
 * 但城市命中文档（如故宫博物院）的 BM25 召回缺口；
 * 步骤 2：PLANNING 类查询规则化扩展检索文本（零 LLM，同时作用于 BM25 与 KNN）。</p>
 *
 * <p>BF-9（E-68）：注册迁至 {@code FrameworkRagAutoConfiguration}
 * #EnableConfigurationProperties 通道（原 @Component 退役防双注册——E-63）。</p>
 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "travel.rag.retrieval")
public class RagRetrievalProperties {

    /** city 参与评分时的底分 boost（constant 加分，不影响文本相对顺序） */
    private double cityScoreBoost = 0.5;

    // CV-E3（op3）：planning-expansion-enabled/planning-trigger-keywords/planning-expansion-words
    // 三键退役（唯一消费者 RuleBasedPlanningQueryExpander 已删=零生产调用 grep 实锚；
    // Nacos 面清理入 G6 payload）
}
