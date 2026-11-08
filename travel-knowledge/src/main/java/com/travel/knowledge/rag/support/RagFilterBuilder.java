package com.travel.knowledge.rag.support;

import com.travel.knowledge.rag.support.SourceAuthorityRegistry;

import com.agentic.framework.rag.support.query.MilvusExprBuilder;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.config.RagRetrievalProperties;
import lombok.RequiredArgsConstructor;
import org.elasticsearch.index.query.QueryBuilder;
import org.elasticsearch.index.query.QueryBuilders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询意图 → ES/Milvus 过滤条件构建器（F40/P1）。
 *
 * <p>统一把 {@link QueryIntent} 的字段转为 ES bool 查询与 Milvus search expr，
 * 消除 naive/hybrid 重复过滤代码。</p>
 *
 * <p>F44/P3：free_entry 已写入 ES mapping 与 Milvus schema，freeOnly 参与过滤。</p>
 *
 * <p>M8-9e：city 从“只过滤”升级为“过滤 + 参与评分”——保留 filter(city) 召回约束，
 * 同时追加 should(term(city).boost(cityScoreBoost)) 底分，使名称/描述不含查询词
 * 但城市命中的文档（如故宫博物院）可被 BM25 召回。</p>
 *
 * <p>CG-A4：名称型查询 type 软过滤——"银沙滩公园在大连哪个区"类实体事实问询中，type 关键词
 * 来自实体名本体（"公园/文化广场"）而目标文档 type 常相反（V057/V085/V101 实锚 MISS 全因），
 * 硬过滤必排除正确目标。回滚键 {@code travel.rag.type-filter.name-query-soft}
 * （默认 false=现行为硬过滤；true=名称型查询 ES 面 type 降 should（不排除仅加分，msm(1) 由
 * city-should 承载）+ Milvus 面 type 从 expr 移除）。</p>
 */
@Component
@RequiredArgsConstructor
public class RagFilterBuilder {

    private final RagRetrievalProperties retrievalProperties;

    /** CH-A5⑤：免票词经 QU 配置单源读取（原 stripFreeWords 内联字面量已删） */
    private final com.travel.knowledge.rag.config.QueryUnderstandingProperties queryUnderstandingProperties;

    /** CG-A4：名称型查询 type 软过滤回滚键；false=现行为（E-33 缺省字节等价） */
    @Value("${travel.rag.type-filter.name-query-soft:false}")
    private boolean nameQueryTypeSoft;

    /** MR-E1：来源权威度注册表（travel.rag.source-registry；空注册表=查询结构零变更，E-33） */
    private SourceAuthorityRegistry sourceAuthorityRegistry;

    /** MR-E1：optional 注入（未注入/空注册表=现状查询结构零变更） */
    @Autowired(required = false)
    void setSourceAuthorityRegistry(SourceAuthorityRegistry sourceAuthorityRegistry) {
        this.sourceAuthorityRegistry = sourceAuthorityRegistry;
    }

    /**
     * 构建 ES 查询：multiMatch(name,description) + city 底分 + 可选 city/type/free 过滤
     */
    public QueryBuilder esQuery(QueryIntent intent, String queryText) {
        var bool = QueryBuilders.boolQuery();
        String text = queryText == null ? "" : queryText.trim();
        List<QueryBuilder> should = new ArrayList<>();
        if (intent != null) {
            // F84：免费语义词仅用于过滤（free_entry=1），不参与文本 must。
            // 否则查询"免费"只存在于 tags，name/description 均无该词 → naive/hybrid BM25 必 0 命中。
            if (intent.freeOnly()) {
                text = stripFreeWords(text);
            }
            if (StringUtils.hasText(intent.city())) {
                bool.filter(QueryBuilders.termQuery("city", intent.city()));
                // M8-9e：city 底分——只影响“能否被召回”与恒定加分，不影响文本相对顺序
                should.add(QueryBuilders.termQuery("city", intent.city())
                        .boost((float) retrievalProperties.getCityScoreBoost()));
            }
            if (StringUtils.hasText(intent.type())) {
                if (nameQueryTypeSoft && isNameQuery(intent.rawQuery())) {
                    // CG-A4：软模式——type 降 should（不排除仅加分）；既有 msm(1) 由 city-should
                    // 承载（city filter 硬约束下城内文档恒满足），目标文档不再被 type 排除
                    bool.should(QueryBuilders.termQuery("type", intent.type()));
                } else {
                    bool.filter(QueryBuilders.termQuery("type", intent.type()));
                }
            }
            if (intent.freeOnly()) {
                bool.filter(QueryBuilders.termQuery("free_entry", 1));
            }
        }
        if (StringUtils.hasText(text)) {
            should.add(QueryBuilders.multiMatchQuery(text, "name", "description"));
        }
        if (!should.isEmpty()) {
            for (QueryBuilder s : should) {
                bool.should(s);
            }
            bool.minimumShouldMatch(1);
        } else {
            bool.must(QueryBuilders.matchAllQuery());
        }
        // MR-E1：来源权威度加权——注册表非空时按 source 追加 should 加权分量（authority=term
        // boost，影响排序）；空注册表=查询结构零变更（E-33）。注意：现 ES 文档尚无 source 字段，
        // 分量实际命中需重灌索引（见《冲突治理字段缺口报告》20260918）。
        if (sourceAuthorityRegistry != null && sourceAuthorityRegistry.isActive()) {
            sourceAuthorityRegistry.getRegistry().forEach((source, authority) ->
                    bool.should(QueryBuilders.termQuery("source", source)
                            .boost((float) (double) authority)));
        }
        return bool;
    }

    private String stripFreeWords(String text) {
        String t = text;
        for (String w : queryUnderstandingProperties.getFreeTicketKeywords()) {
            t = t.replace(w, "").trim();
        }
        return t;
    }

    /** CG-A4：名称型查询信号——对命名实体的事实性问询（区划/位置/地址）；contains 语义与
     *  detectCity 同族，60 条 name_district 金标 100% 含"哪个区"实锚。 */
    /** CJ-D4：定位词 yml 单源 travel.rag.query-understanding.locate-words（knowledge yml
     *  载体注释"CJ-D4 明文清剿：单源在此"）；内联 List.of 删——同值迁移（既有 isNameQuery
     *  测试零改动应绿）。 */
    private boolean isNameQuery(String rawQuery) {
        if (rawQuery == null) {
            return false;
        }
        for (String marker : queryUnderstandingProperties.getLocateWords()) {
            if (rawQuery.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** CM-F2：约束前置过滤 ES 重载——ratingMin gte/ticketPriceMax lte/free_entry term
     *  前置进 bool filter（检索面早滤=候选池精准；后置 ConstraintFilterEngine 保留为兜底）。 */
    public org.elasticsearch.index.query.QueryBuilder esQuery(QueryIntent intent, String queryText,
                                                              ConstraintRequestParams constraint) {
        var bool = (org.elasticsearch.index.query.BoolQueryBuilder) esQuery(intent, queryText);
        if (constraint != null && !constraint.absent()) {
            if (constraint.ratingMin() != null) {
                bool.filter(org.elasticsearch.index.query.QueryBuilders
                        .rangeQuery("rating").gte(constraint.ratingMin().doubleValue()));
            }
            if (constraint.ticketPriceMax() != null) {
                bool.filter(org.elasticsearch.index.query.QueryBuilders
                        .rangeQuery("ticketPrice").lte(constraint.ticketPriceMax().doubleValue()));
            }
            if (Boolean.TRUE.equals(constraint.freeOnly())) {
                bool.filter(org.elasticsearch.index.query.QueryBuilders.termQuery("free_entry", 1));
            }
        }
        return bool;
    }

    /** CM-F2：约束前置过滤 Milvus parts 重载——rating/ticketPrice range + free_entry eq。 */
    public List<String> milvusExprParts(QueryIntent intent, ConstraintRequestParams constraint) {
        List<String> parts = new ArrayList<>(milvusExprParts(intent) == null
                ? List.of() : milvusExprParts(intent));
        if (constraint != null && !constraint.absent()) {
            if (constraint.ratingMin() != null) {
                parts.add("rating >= " + constraint.ratingMin().toPlainString());
            }
            if (constraint.ticketPriceMax() != null) {
                parts.add("ticketPrice <= " + constraint.ticketPriceMax().toPlainString());
            }
            if (Boolean.TRUE.equals(constraint.freeOnly())) {
                parts.add("free_entry == 1");
            }
        }
        return parts;
    }

        /**
     * 构建 Milvus search expr；无过滤条件返回 null（不传 withExpr）
     */
    public String milvusExpr(QueryIntent intent) {
        List<String> parts = milvusExprParts(intent);
        return (parts == null || parts.isEmpty()) ? null : String.join(" && ", parts);
    }

    /** CL-C6-2②：parts 直返变体（结构化多对面消费；null intent=null；空集=空列表）。 */
    public List<String> milvusExprParts(QueryIntent intent) {
        if (intent == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(intent.city())) {
            // S-E0：参数化构建器（C-08-01 注入清偿）
            parts.add(MilvusExprBuilder.eq("city", intent.city()));
        }
        // CG-A4：软模式名称型查询 type 从 expr 移除（Milvus expr 无加权面，方案允许"移除或改加权"）
        if (StringUtils.hasText(intent.type())
                && !(nameQueryTypeSoft && isNameQuery(intent.rawQuery()))) {
            parts.add(MilvusExprBuilder.eq("type", intent.type()));
        }
        if (intent.freeOnly()) {
            parts.add("free_entry == 1");
        }
        return parts;
    }
}
