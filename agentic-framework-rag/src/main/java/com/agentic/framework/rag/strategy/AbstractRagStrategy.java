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
 * {@link #recordDegraded} 降级观测钩子。旅游语义（城市/类型放宽规则、精确名置顶、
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
        List<T> selected;
        try {
            selected = selectCandidates(results == null ? Collections.emptyList() : results, topK);
        } catch (Exception e) {
            log.warn("[{}] 候选筛选异常，回退顺序截断: {}", getType(), e.getMessage());
            selected = truncate(results, topK);
        }
        List<T> gated = applyGate(selected);
        List<T> ranked = boostRank(gated, expanded);
        List<T> enriched = enrich(ranked);
        log.info("[{}] 检索完成, 耗时={}ms, 结果数={}",
                getType(), System.currentTimeMillis() - start, enriched.size());
        return enriched;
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
