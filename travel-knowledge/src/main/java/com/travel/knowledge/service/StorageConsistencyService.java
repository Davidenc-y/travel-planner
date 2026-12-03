package com.travel.knowledge.service;

import com.travel.knowledge.repository.AttractionMapper;
import io.milvus.client.MilvusServiceClient;
import io.milvus.param.dml.QueryParam;
import io.milvus.response.QueryResultsWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CV-B5（op3）：三库对账（MySQL/ES/Milvus 差集面）——missingInEs/missingInMilvus/
 * orphanInEs/orphanInMilvus（各列表封顶 200，防大差集拖爆响应面）。ES 侧经
 * EsDocumentStore matchAll 分批（search 已有 size 上限面）；Milvus 经 QueryParam
 * expr 主键拉取。存储异常按空集+error 键登记（fail-soft，不 500 对账面）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageConsistencyService {

    private static final int LIST_CAP = 200;
    /** CV 审计修复：原值 "attractions" 与真实索引名不符（ETL/RAG 各消费方均为 attraction_index）→ 对账恒报
     *  es=0+esError=index_not_found、missingInEs 封顶 200=假告警。 */
    private static final String ES_INDEX = "attraction_index";
    private static final String MILVUS_COLLECTION = "attraction_vectors";

    private final AttractionMapper attractionMapper;
    private final com.travel.knowledge.store.EsDocumentStore esDocumentStore;
    private final MilvusServiceClient milvusClient;
    private final com.travel.knowledge.config.MilvusConfig milvusConfig;

    public Map<String, Object> consistency() {
        List<String> mysqlIds = new ArrayList<>();
        try {
            attractionMapper.selectAllViews()
                    .forEach(a -> mysqlIds.add(String.valueOf(a.getId())));
        } catch (Exception e) {
            log.warn("[Consistency] MySQL 读取失败: {}", e.getMessage());
        }
        Set idsSet = new Set(mysqlIds);

        List<String> esIds = new ArrayList<>();
        String esError = null;
        try {
            var hits = esDocumentStore.search(ES_INDEX,
                    org.elasticsearch.index.query.QueryBuilders.matchAllQuery(),
                    Math.max(1000, mysqlIds.size() + 100));
            for (var hit : hits) {
                esIds.add(hit.getId());
            }
        } catch (Exception e) {
            esError = String.valueOf(e.getMessage());
            log.warn("[Consistency] ES 读取失败: {}", e.getMessage());
        }

        List<String> milvusIds = new ArrayList<>();
        String milvusError = null;
        try {
            io.milvus.param.R<io.milvus.grpc.QueryResults> resp = milvusClient.query(
                    QueryParam.newBuilder()
                            .withCollectionName(milvusConfig.collectionName())
                            .withExpr("id != \"\"")
                            .withOutFields(List.of("id"))
                            .withLimit((long) Math.max(1000, mysqlIds.size() + 100))
                            .build());
            if (resp != null && resp.getStatus() == 0 && resp.getData() != null) {
                QueryResultsWrapper wrapper = new QueryResultsWrapper(resp.getData());
                for (QueryResultsWrapper.RowRecord rec : wrapper.getRowRecords()) {
                    Object id = rec.get("id");
                    if (id != null) {
                        milvusIds.add(String.valueOf(id));
                    }
                }
            } else {
                milvusError = resp == null ? "null response" : String.valueOf(resp.getMessage());
            }
        } catch (Exception e) {
            milvusError = String.valueOf(e.getMessage());
            log.warn("[Consistency] Milvus 读取失败: {}", e.getMessage());
        }

        Set esSet = new Set(esIds);
        Set milvusSet = new Set(milvusIds);

        // CW-D3：结构化对账面（原字段保留；新增 sampleIds/truncated/esOk/milvusOk/errorCode）
        List<String> missingInEs = mysqlIds.stream().filter(id -> !esSet.contains(id)).toList();
        List<String> missingInMilvus = mysqlIds.stream().filter(id -> !milvusSet.contains(id)).toList();
        List<String> orphanInEs = esIds.stream().filter(id -> !idsSet.contains(id)).toList();
        List<String> orphanInMilvus = milvusIds.stream().filter(id -> !idsSet.contains(id)).toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mysql", mysqlIds.size());
        out.put("es", esIds.size());
        out.put("milvus", milvusIds.size());
        out.put("missingInEs", cap(missingInEs));
        out.put("missingInMilvus", cap(missingInMilvus));
        out.put("orphanInEs", cap(orphanInEs));
        out.put("orphanInMilvus", cap(orphanInMilvus));
        out.put("sampleIds", cap(missingInEs.size() >= missingInMilvus.size() ? missingInEs : missingInMilvus));
        out.put("truncated", missingInEs.size() > LIST_CAP || missingInMilvus.size() > LIST_CAP
                || orphanInEs.size() > LIST_CAP || orphanInMilvus.size() > LIST_CAP);
        out.put("esOk", esError == null);
        out.put("milvusOk", milvusError == null);
        String worst = esError != null ? esError : milvusError;
        if (worst != null) {
            out.put("errorCode", com.travel.common.enums.TaskErrorCode.classify(worst).code());
        }
        if (esError != null) {
            out.put("esError", esError);
        }
        if (milvusError != null) {
            out.put("milvusError", milvusError);
        }
        return out;
    }

    private static List<String> cap(List<String> ids) {
        return ids.size() <= LIST_CAP ? ids : ids.subList(0, LIST_CAP);
    }

    /** 测试缝：可注入集合面（直构差集断言用）。 */
    static class Set {
        private final java.util.Set<String> delegate;

        Set(List<String> ids) {
            this.delegate = new java.util.HashSet<>(ids);
        }

        boolean contains(String id) {
            return delegate.contains(id);
        }
    }
}
