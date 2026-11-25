package com.agentic.framework.rag.strategy;

import com.agentic.framework.rag.model.RagQuery;
import com.agentic.framework.rag.model.RagResult;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * BU-9b：RAG 策略六扩展点模板（泛型中立面，T 绑定业务结果类型）。
 *
 * <p>管线（final 承载编排，子类只填扩展点）：查询扩展 {@link #expandQuery} →
 * 检索 {@link #doRetrieve} → 空结果放宽 {@link #relaxQuery}（返回 null=不支持放宽）→
 * 候选筛选 {@link #selectCandidates}（异常回退顺序截断 {@link #truncate}）→
 * 置顶加权 {@link #boostRank} → 结果补全 {@link #enrich}；全程墙钟日志+
 * {@link #recordDegraded} 降级观测钩子。领域语义（类型放宽规则、精确名置顶、
 * 事实补全器）全部经钩子留业务（上浮零业务依赖）。</p>
 *
 * @param <T> 业务检索结果类型（绑定 RagResult 子类）
 */
@Slf4j
public abstract class AbstractRagStrategy<T extends RagResult> implements RagStrategyPort {

    /** BV-6：neutral result gate hook; business supplies the confidence-marking policy. */
    @FunctionalInterface
    public interface ResultGate<R extends RagResult> {
        List<R> apply(List<R> results);
    }

    private volatile ResultGate<T> gate; // BW-5⑥：跨线程 retrieve 读/setGate 写的可见性

    /** Optional gate, invoked after candidate selection and before rank boosting. */
    public final void setGate(ResultGate<T> gate) {
        this.gate = gate;
    }

    @Override
    public final List<? extends RagResult> retrieve(RagQuery query, int topK) {
        log.info("[{}] query={}, topK={}", getType(), query.rawQuery(), topK);
        long start = System.currentTimeMillis();
        String expanded = expandQuery(query.rawQuery());
        RagQuery retrievalQuery = new RagQuery(expanded, query.attrs());
        int poolSize = retrievalPoolSize(topK);
        List<T> results;
        try {
            results = doRetrieve(retrievalQuery, poolSize);
            if (results == null || results.isEmpty()) {
                RagQuery relaxed = relaxQuery(retrievalQuery);
                if (relaxed != null) {
                    List<T> fallback = doRetrieve(relaxed, poolSize);
                    if (fallback != null && !fallback.isEmpty()) {
                        log.warn("[{}] 原查询检索为空，放宽后命中 {} 条", getType(), fallback.size());
                        results = fallback;
                    } else {
                        recordDegraded("empty_relax");
                        log.warn("[{}] 原查询检索为空，放宽后仍为空", getType());
                    }
                }
            }
        } catch (Exception e) {
            log.error("[{}] 检索失败", getType(), e);
            results = Collections.emptyList();
        }
        // CU-5：截断前置顶钩子——在【完整候选池】上重排（默认直通=零行为变化）。
        // 置后置的 boostRank 只能看到已截断的 topK，无法救回排在截断线之外的精确命中
        // （遗留 #25：真实直答链路 topK=3，目标原始排第 4 → 截断即丢弃，置顶规则无从生效）。
        List<T> pooled = results == null ? Collections.emptyList() : results;
        try {
            List<T> reordered = preSelectBoost(pooled, expanded);
            pooled = reordered == null ? pooled : reordered;
        } catch (Exception e) {
            log.warn("[{}] 截断前置顶异常，保持原候选池顺序: {}", getType(), e.getMessage());
        }
        List<T> selected;
        try {
            selected = selectCandidates(pooled, topK);
        } catch (Exception e) {
            log.warn("[{}] 候选筛选异常，回退顺序截断: {}", getType(), e.getMessage());
            selected = truncate(pooled, topK);
        }
        List<T> gated = applyGate(selected);
        List<T> ranked = boostRank(gated, expanded);
        List<T> enriched = enrich(ranked);
        log.info("[{}] 检索完成, 耗时={}ms, 结果数={}",
                getType(), System.currentTimeMillis() - start, enriched.size());
        return enriched;
    }

    /**
     * CU-5：截断前置顶钩子——入参为 doRetrieve 返回的【完整候选池】（未经 topK 截断）。
     *
     * <p>与 {@link #boostRank} 的区别：boostRank 作用于已截断的候选，只能在其内部重排；
     * 本钩子作用于完整池，可把排在截断线之外的条目提前，使其进入候选。缺省直通（返回入参）
     * =对所有既有策略零行为变化；仅业务子类按需覆写。返回 null 视为直通；抛异常时保持原序
     * （与 selectCandidates 异常回退同律，fail-open 不阻断检索）。</p>
     *
     * @param pool      完整候选池（可能大于 topK）
     * @param rawQuery  扩展前的原始查询（与 boostRank 入参同源）
     * @return 重排后的候选池；null=保持原序
     */
    protected List<T> preSelectBoost(List<T> pool, String rawQuery) {
        return pool;
    }

    private List<T> applyGate(List<T> selected) {
        if (gate == null) {
            return selected;
        }
        try {
            List<T> out = gate.apply(selected);
            return out == null ? selected : out;
        } catch (Exception e) {
            log.warn("[{}] result gate failed, keep ungated candidates: {}", getType(), e.getMessage());
            return selected;
        }
    }

    /** 查询文本扩展（默认直通；业务桥接扩展器） */
    protected String expandQuery(String rawQuery) {
        return rawQuery;
    }

    /** 检索核心（唯一抽象点——检索内核经既有 Retriever SPI 在业务子类装配） */
    protected abstract List<T> doRetrieve(RagQuery query, int poolSize) throws Exception;

    /** 空结果放宽查询（默认 null=不支持放宽；业务桥接类型放宽规则） */
    protected RagQuery relaxQuery(RagQuery query) {
        return null;
    }

    /** 检索池大小（默认 topK；业务覆写放大） */
    protected int retrievalPoolSize(int topK) {
        return topK;
    }

    /** 候选筛选（默认顺序截断；业务桥接质量过滤器） */
    protected List<T> selectCandidates(List<T> results, int topK) {
        return truncate(results, topK);
    }

    /** 置顶加权（默认直通；业务桥接精确名命中规则） */
    protected List<T> boostRank(List<T> selected, String rawQuery) {
        return selected;
    }

    /** 结果补全（默认直通；业务桥接补全器） */
    protected List<T> enrich(List<T> ranked) {
        return ranked;
    }

    /** 降级观测（默认无操作；业务桥接指标） */
    protected void recordDegraded(String reason) {
    }

    /** 顺序截断（回退面） */
    protected List<T> truncate(List<T> results, int topK) {
        if (results == null || results.size() <= topK) {
            return results == null ? Collections.emptyList() : results;
        }
        return new ArrayList<>(results.subList(0, topK));
    }
}
