package com.travel.knowledge.strategy;

import com.agentic.framework.rag.core.RagQuery;
import com.agentic.framework.rag.core.RetrievedDoc;
import com.agentic.framework.rag.core.Retriever;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.support.RagFilterBuilder;
import com.travel.knowledge.rag.model.RetrievedSearchDoc;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.store.EsDocumentStore;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.search.SearchHit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Naive RAG 策略
 *
 * <p>单路 BM25 文本检索（仅 Elasticsearch），不做向量检索。</p>
 *
 * <p>适用场景：关键词明确、短文本查询。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component("naiveRag")
@SuppressWarnings("deprecation")
public class NaiveRagStrategy extends AbstractRagStrategy implements Retriever {

    private static final String INDEX_NAME = "attraction_index";

    private final EsDocumentStore esStore;
    private final RagFilterBuilder ragFilterBuilder;

    @Autowired
    public NaiveRagStrategy(EsDocumentStore esStore, RagFilterBuilder ragFilterBuilder) {
        this.esStore = esStore;
        this.ragFilterBuilder = ragFilterBuilder;
    }

    @Override
    protected List<SearchResult> doRetrieve(QueryIntent intent, int topK) throws Exception {
        List<SearchResult> results = new ArrayList<>();
        // M3-3：统一经 EsDocumentStore 检索
        for (SearchHit hit : esStore.search(INDEX_NAME,
                ragFilterBuilder.esQuery(intent, intent.rawQuery()), topK)) {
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
        return results;
    }

    @Override
    public String getType() {
        return "naive";
    }

    /** BF-6（E-67）：Retriever SPI 段名——naive=单路 BM25/ES 文本检索。 */
    @Override
    public String segment() {
        return "bm25";
    }

    /**
     * BF-6（E-67）：Retriever SPI 入口——委托既有 doRetrieve（BM25/ES），
     * 文本查询构造最小 QueryIntent（无 city/type 过滤语义）；失败返回空列表（SPI 契约禁抛业务异常）。
     */
    @Override
    public List<RetrievedDoc> retrieve(RagQuery query, int topK) {
        try {
            return doRetrieve(new QueryIntent(null, null, List.of(), false, query.text()), topK).stream()
                    .map(r -> (com.agentic.framework.rag.core.RetrievedDoc) new RetrievedSearchDoc(r))
                    .toList();
        } catch (Exception e) {
            log.warn("[NaiveRagStrategy] bm25 段检索失败返回空: {}", e.getMessage());
            return List.of();
        }
    }
}
