package com.travel.knowledge.strategy;

import com.agentic.framework.rag.core.RetrievedDoc;
import com.agentic.framework.rag.model.RagResult;
import com.agentic.framework.rag.strategy.AbstractRagStrategy;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.model.RetrievedSearchDoc;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.rag.quality.CandidateQualityFilter;
import com.travel.knowledge.rag.quality.ExactMatchBoostRule;
import com.travel.knowledge.rag.quality.QualityProperties;
import com.travel.knowledge.rag.expander.QueryExpander;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import com.travel.knowledge.rag.support.AttractionEnricher;
import com.travel.knowledge.rag.support.RagFilterBuilder;
import com.travel.knowledge.rerank.RerankGate;
import com.travel.knowledge.rerank.RerankProperties;
import com.travel.knowledge.store.EsDocumentStore;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.search.SearchHit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Naive RAG 策略。
 *
 * <p>BU-9b-ii-b（四实现骨架迁移第一件=模式证明）：继承框架
 * 框架 com.agentic.framework.rag.strategy.AbstractRagStrategy（六钩子桥接业务组件），同时保留业务
 * {@link RagStrategy} 意图面与 {@link Retriever} SPI 面——双面并存：</p>
 * <ul>
 *   <li>意图面 {@code retrieve(QueryIntent, topK)}：RagDispatcher 既有调用面——
 *       桥接上下文（currentIntent）装载后进框架模板管线；</li>
 *   <li>SPI 面 {@code retrieve(model.RagQuery, topK)}：BF-6/E-67 既有段检索
 *       （BW-9a①：core.RagQuery 已删，SPI/策略面统一 model.RagQuery——
 *       两个既有面——同简名邻包披露）。</li>
 * </ul>
 *
 * <p>六钩子桥接语义与业务模板逐条对齐：扩展（queryExpander，仅 rawQuery）/
 * 候选筛选（qualityFilter，异常回退截断——模板已兜底）/置顶（exactMatchBoostRule
 * +qualityProperties 门控）/补全（attractionEnricher）/降级观测（routingMetrics）/
 * 放宽（naive 无类型过滤语义=不支持，null 直通）。检索内核=既有 Retriever SPI
 * 同源 EsDocumentStore 路径零变更。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component("naiveRag")
@SuppressWarnings("deprecation")
public class NaiveRagStrategy extends AbstractRagStrategy<SearchResult>
        implements com.agentic.framework.rag.strategy.RagStrategyPort {

    private static final String INDEX_NAME = "attraction_index";

    private final EsDocumentStore esStore;
    private final RagFilterBuilder ragFilterBuilder;

    /** 业务六扩展点（BU-9b-ii-b：框架钩子桥接的注入面；optional=直构单测 null 直通） */
    protected AttractionEnricher attractionEnricher;
    protected RagRoutingMetrics routingMetrics;
    protected CandidateQualityFilter qualityFilter;
    protected QualityProperties qualityProperties;
    protected QueryExpander queryExpander;
    protected ExactMatchBoostRule exactMatchBoostRule;
    private RerankGate rerankGate;

    /** BV-1 audit：意图随 RagQuery.attrs 每请求下传，单例策略禁止保存当前请求状态。 */
    private static final String ATTR_INTENT = "intent";

    @Autowired
    public NaiveRagStrategy(EsDocumentStore esStore, RagFilterBuilder ragFilterBuilder) {
        this.esStore = esStore;
        this.ragFilterBuilder = ragFilterBuilder;
    }

    @Autowired(required = false)
    void setAttractionEnricher(AttractionEnricher attractionEnricher) {
        this.attractionEnricher = attractionEnricher;
    }

    @Autowired(required = false)
    void setRoutingMetrics(RagRoutingMetrics routingMetrics) {
        this.routingMetrics = routingMetrics;
    }

    @Autowired(required = false)
    void setQualityFilter(CandidateQualityFilter qualityFilter) {
        this.qualityFilter = qualityFilter;
    }

    @Autowired(required = false)
    void setQualityProperties(QualityProperties qualityProperties) {
        this.qualityProperties = qualityProperties;
    }

    @Autowired(required = false)
    void setQueryExpander(QueryExpander queryExpander) {
        this.queryExpander = queryExpander;
    }

    @Autowired(required = false)
    void setExactMatchBoostRule(ExactMatchBoostRule exactMatchBoostRule) {
        this.exactMatchBoostRule = exactMatchBoostRule;
    }

    @Autowired(required = false)
    void setRerankProperties(RerankProperties rerankProperties) {
        if (rerankProperties != null) {
            this.rerankGate = new RerankGate(rerankProperties);
            setGate(results -> rerankGate.apply(results));
        }
    }

    /** 业务意图面（CJ-E5 轮二：@Override 移交 Port 面；Dispatcher/ToolProvider 经 Port 桥调用）——每请求意图快照经 attrs 下传。 */
    public List<SearchResult> retrieve(QueryIntent intent, int topK) {
        String raw = queryExpander == null ? intent.rawQuery() : queryExpander.expand(intent);
        // CJ-E5 轮一：intent 经 port 面 withIntentPayload 挂载（解包在业务侧）
        List<? extends RagResult> out = super.retrieve(
                new com.agentic.framework.rag.model.RagQuery(
                        raw, Map.of(ATTR_INTENT, intent)).withIntentPayload(intent), topK);
        @SuppressWarnings("unchecked")
        List<SearchResult> typed = (List<SearchResult>) out;
        return typed;
    }

    @Override
    protected List<SearchResult> doRetrieve(com.agentic.framework.rag.model.RagQuery query, int poolSize) {
        QueryIntent base = intentFrom(query);
        QueryIntent intent = base == null
                ? new QueryIntent(null, null, List.of(), false, query.rawQuery())
                : new QueryIntent(base.city(), base.type(),
                        base.keywords(), base.freeOnly(), query.rawQuery());
        List<SearchResult> results = new ArrayList<>();
        try {
            // M3-3：统一经 EsDocumentStore 检索（既有 Retriever SPI 同源路径零变更）
            for (SearchHit hit : esStore.search(INDEX_NAME,
                    ragFilterBuilder.esQuery(intent, query.rawQuery()), poolSize)) {
                var sourceMap = hit.getSourceAsMap();
                results.add(SearchResult.builder()
                        .docId(hit.getId())
                        .title((String) sourceMap.get("name"))
                        .snippet((String) sourceMap.get("description"))
                        .score(hit.getScore())
                        .imageUrl((String) sourceMap.getOrDefault("imageUrl", ""))
                        .source("es")
                        .build());
            }
        } catch (Exception e) {
            log.warn("[NaiveRagStrategy] bm25 检索失败返回空: {}", e.getMessage());
        }
        return results;
    }

    @Override
    protected List<SearchResult> selectCandidates(List<SearchResult> results, int topK) {
        return qualityFilter == null ? truncate(results, topK) : qualityFilter.select(results, topK);
    }

    @Override
    protected List<SearchResult> boostRank(List<SearchResult> selected, String rawQuery) {
        return exactMatchBoostRule != null && qualityProperties != null
                && qualityProperties.isExactMatchBoost()
                ? exactMatchBoostRule.apply(selected, rawQuery,
                        qualityProperties.isExactMatchContainBoost(),
                        qualityProperties.getExactMatchContainMinNameLen())
                : selected;
    }

    /** CU-5（遗留 #25 补修）：截断前置顶——语义同 HybridRagStrategy.preSelectBoost（两策略同构）。 */
    @Override
    protected List<SearchResult> preSelectBoost(List<SearchResult> pool, String rawQuery) {
        return exactMatchBoostRule != null && qualityProperties != null
                && qualityProperties.isExactMatchBoost()
                && qualityProperties.isExactMatchContainBoost()
                ? exactMatchBoostRule.apply(pool, rawQuery,
                        qualityProperties.isExactMatchContainBoost(),
                        qualityProperties.getExactMatchContainMinNameLen())
                : pool;
    }

    @Override
    protected List<SearchResult> enrich(List<SearchResult> ranked) {
        return attractionEnricher == null ? ranked : attractionEnricher.enrich(ranked);
    }

    @Override
    protected void recordDegraded(String reason) {
        if (routingMetrics != null) {
            routingMetrics.recordDegraded(reason);
        }
    }

    private static QueryIntent intentFrom(com.agentic.framework.rag.model.RagQuery query) {
        // CJ-E5 轮一：port 面 intentPayload 优先（业务侧 cast），attrs 旧键兼容（Hybrid 对称）
        Object value = query.intentPayload() != null ? query.intentPayload() : query.attrs().get(ATTR_INTENT);
        return value instanceof QueryIntent intent ? intent : null;
    }

    @Override
    public String getType() {
        return "naive";
    }

}
