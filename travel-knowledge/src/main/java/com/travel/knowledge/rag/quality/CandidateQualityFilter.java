package com.travel.knowledge.rag.quality;

import com.travel.knowledge.rag.model.SearchResult;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * M8-9d：候选质量感知截断（enabled=true 时装配）。
 *
 * <p>对放大后的召回池按「融合分 × (1 + α×质量分)」降序截断 topK：
 * 只重排/截断、不删除，全部低质量时仍返回 topK（召回不为空）；
 * 精确查询相关分显著高时质量加权的相对影响小，不会误伤唯一相关冷门 POI。
 * 任何异常 fail-open 回退顺序截断（复用 {@code recordDegraded("quality_fallback")}）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "travel.rag.quality", name = "enabled", havingValue = "true")
public class CandidateQualityFilter {

    private final CandidateQualityScorer scorer;
    private final QualityProperties properties;
    private final RagRoutingMetrics routingMetrics;

    /** CV-E1：rerank 主排序键开关（默认 false=现行为逐字节；A/B 归审计段后决定置 true）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.rerank-primary-sort:false}")
    private boolean rerankPrimarySort;

    /**
     * @param pool  放大后的候选池（融合分降序）
     * @param topK  最终返回条数
     * @return 质量加权截断后的 topK（≤ topK）
     */
    public List<SearchResult> select(List<SearchResult> pool, int topK) {
        if (pool == null || pool.isEmpty() || topK <= 0 || pool.size() <= topK) {
            return pool;
        }
        try {
            // CU-6（遗留 #25）：名称精确/包含式命中的条目优先（ExactMatchBoostRule 在截断前打标）。
            // 本过滤器按"融合分×质量加权"重排后才截断，命中条目的融合分若偏低会被重排到截断线外
            // （真实直答链路 topK=3、目标原始第 4 即被丢弃），故把命中提到排序键首位。
            // 无任何命中标记时 comparator 退化为原"分数 + 原池位置"双键=行为逐字节等价。
            // CV-E1：开关 true 且池带 rerankScore → 主键 rerankScore desc、次键既有质量分
            //（exactMatch 首键保留=CU-6/#25 语义；方案字面未提删除故不删）。
            boolean rerankPrimary = rerankPrimarySort
                    && pool.stream().anyMatch(r -> r.getRerankScore() != null);
            Comparator<SearchResult> comparator = Comparator
                    .comparing((SearchResult r) -> !Boolean.TRUE.equals(r.getExactMatch()))
                    .thenComparing(rerankPrimary
                            ? Comparator.comparingDouble(
                                    (SearchResult r) -> r.getRerankScore() == null
                                            ? Double.NEGATIVE_INFINITY
                                            : r.getRerankScore()).reversed()
                            : Comparator.comparingDouble(this::adjustedScore).reversed())
                    .thenComparingInt(pool::indexOf);
            List<SearchResult> selected = pool.stream()
                    .sorted(comparator)
                    .limit(topK)
                    .toList();
            log.info("[QualityFilter] 候选池 {} 条 → topK {} 条（质量加权截断）",
                    pool.size(), selected.size());
            return selected;
        } catch (Exception e) {
            log.warn("[QualityFilter] 质量截断失败，回退顺序截断: {}", e.getMessage());
            if (routingMetrics != null) {
                routingMetrics.recordDegraded("quality_fallback");
            }
            return new ArrayList<>(pool.subList(0, Math.min(topK, pool.size())));
        }
    }

    /** 最终分：融合分 × (1 + α×质量分)；融合分 ≤ 0 时纯按质量分排序 */
    private double adjustedScore(SearchResult r) {
        double quality = scorer.score(r);
        double score = r.getScore();
        return score > 0 ? score * (1 + properties.getWeight() * quality) : quality;
    }
}
