package com.travel.knowledge.rerank;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * M4-6：Rerank 配置（对应 yml {@code travel.rag.rerank.*}）。
 *
 * <p>默认 type=none（{@link NoopReranker} 直通），行为与现状一致，回归零风险；
 * 切换 dashscope 启用 {@link DashScopeReranker}（qwen3.7-text-rerank）。</p>
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "travel.rag.rerank")
public class RerankProperties {

    /** rerank 实现类型：none（默认，直通）/ dashscope */
    private String type = "none";

    /** CK-E5：DashScope rerank 端点 URL（原 ENDPOINT 硬编码常量 yml 化；默认=原值逐字节）。 */
    private String endpoint =
            "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";

    /** CK-E5：模型键单源（原 DashScopeReranker 构造器 @Value 直注面收敛——键名不变
     *  travel.rag.rerank.model）。CT-A4：代码默认置空+@NotBlank（boot 期 fail-fast，
     *  供值=yml :198/Nacos 双载体同值；缺失=boot 即断，禁静默落默认模型）。 */
    @NotBlank
    private String model;

    /** 精排前内部候选池大小：检索量放大到 max(topK, candidate-pool)，由 rerank 截回 topK */
    private int candidatePool = 20;

    /** DashScope rerank 单次调用硬性超时（毫秒），超时 fail-open */
    @Min(1)
    private long timeoutMs = 2000;

    /** MR-B1：rerank 低置信阈值门控（E-33 默认 0.0=关闭；(0,1] 生效，topScore&lt;threshold 判低置信） */
    private double gateThreshold = 0.0;

    /** AF-1a：hard 级阈值（0.0=关闭 hard 标记，E-33；初值建议 0.02 由 Nacos 审计实弹窗配置，代码默认关闭） */
    private double gateHardThreshold = 0.0;

    /** AG-2a：hard 段逐条模式（默认 false=组级现状逐字保留，E-33；true=组内逐条 score&lt;hard 判定标记，G2 修复） */
    private boolean gateHardPerItem = false;
}
