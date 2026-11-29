package com.travel.knowledge.store;

import lombok.RequiredArgsConstructor;
import org.elasticsearch.action.index.IndexRequest;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.index.query.QueryBuilder;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.builder.SearchSourceBuilder;
import org.elasticsearch.search.sort.FieldSortBuilder;
import org.elasticsearch.search.sort.ScoreSortBuilder;
import org.elasticsearch.search.sort.SortOrder;
import org.elasticsearch.xcontent.XContentType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * M3-3：Elasticsearch 文档访问适配器（写入/检索统一封装），
 * 消灭 AttractionEtlService/HybridRagStrategy/NaiveRagStrategy/SessionContextService 的裸写重复。
 *
 * <p>CV-E2：二级排序键开关 {@code travel.rag.es.tie-break-enabled}（默认 false=现行为
 * 逐字节——纯 _score 序）。开：排序追加 {@code _score desc, rating desc, _id asc}
 * （并列分确定性；rating 数值面由 ETL doc 写入面已承载；missing=排尾）。</p>
 */
@Component
@RequiredArgsConstructor
public class EsDocumentStore {

    private final RestHighLevelClient client;

    /** CV-E2：并列分确定性开关（默认 false=纯 _score 序=现行为）。 */
    @Value("${travel.rag.es.tie-break-enabled:false}")
    private boolean tieBreakEnabled;

    public void index(String index, String docId, Map<String, Object> doc) throws Exception {
        IndexRequest request = new IndexRequest(index)
                .id(docId)
                .source(com.travel.common.util.JsonUtils.toJson(doc), XContentType.JSON);
        client.index(request, RequestOptions.DEFAULT);
    }

    public SearchHit[] search(String index, QueryBuilder query, int size) throws Exception {
        SearchRequest searchRequest = new SearchRequest(index);
        searchRequest.source(buildSource(query, size));
        SearchResponse response = client.search(searchRequest, RequestOptions.DEFAULT);
        return response.getHits().getHits();
    }

    /** 请求体组装（包私有=TieBreak 测试缝；开关开=三级排序追加）。 */
    SearchSourceBuilder buildSource(QueryBuilder query, int size) {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        builder.query(query);
        builder.size(size);
        if (tieBreakEnabled) {
            builder.sort(new ScoreSortBuilder().order(SortOrder.DESC)); // _score desc
            builder.sort(new FieldSortBuilder("rating").order(SortOrder.DESC)
                    .missing("_last")); // 缺 rating 排尾
            builder.sort(new FieldSortBuilder("_id").order(SortOrder.ASC)); // id asc
        }
        return builder;
    }
}
