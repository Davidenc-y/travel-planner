package com.travel.knowledge.store;

import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.SearchResults;
import io.milvus.param.MetricType;
import io.milvus.param.R;
import io.milvus.param.dml.DeleteParam;
import io.milvus.param.dml.InsertParam;
import io.milvus.param.dml.UpsertParam;
import io.milvus.param.dml.SearchParam;
import io.milvus.response.SearchResultsWrapper;
import com.agentic.framework.rag.support.query.MilvusExprs;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M3-3：Milvus 向量库访问适配器（装箱/upsert/search/解析统一封装）。
 * 消灭 AttractionEtlService/HybridRagStrategy/SessionContextService 中的 SDK 裸写重复。
 */
@Slf4j
@Component
public class MilvusVectorStore {

    private final MilvusServiceClient client;

    /** N2/G2（AJ-1a）：查询期 ef 旋钮（R362 修订：SDK 2.3.4 无 withEf，经 withParams JSON 通道注入）。
     * 0=不注入走 SDK 默认（E-33 与现状字节等价）；基准判读后经 Nacos 落值。 */
    private final int efQuery;

    public MilvusVectorStore(MilvusServiceClient client,
                             @Value("${travel.knowledge.milvus.index.ef-query:0}") int efQuery) {
        this.client = client;
        this.efQuery = efQuery;
    }

    /** F31/F35：float[] → List<Float>（Milvus SDK 客户端校验要求） */
    public static List<Float> box(float[] vector) {
        List<Float> out = new ArrayList<>(vector.length);
        for (float v : vector) {
            out.add(v);
        }
        return out;
    }

    /** 按主键 upsert（失败回退 insert），meta 中 id/vector 之外的字段原样写入 */
    public void upsert(String collection, String docId, List<Float> vector,
                       Map<String, Object> meta) {
        List<InsertParam.Field> fields = new ArrayList<>();
        fields.add(new InsertParam.Field("id", Collections.singletonList(docId)));
        fields.add(new InsertParam.Field("vector", Collections.singletonList(vector)));
        for (Map.Entry<String, Object> e : meta.entrySet()) {
            fields.add(new InsertParam.Field(e.getKey(), Collections.singletonList(e.getValue())));
        }
        InsertParam insertParam = InsertParam.newBuilder()
                .withCollectionName(collection).withFields(fields).build();
        try {
            UpsertParam upsertParam = UpsertParam.newBuilder()
                    .withCollectionName(collection).withFields(fields).build();
            // CV-B2（#70）：SDK 返回值收检——R.getStatus()!=0 亦按失败上抛（原静默忽略=
            // 写失败静默缺口）；异常上抛→etlOne 捕获→FAILED（B1 链路接管）
            io.milvus.param.R<?> r = client.upsert(upsertParam);
            requireOk(r, "upsert");
        } catch (Exception e) {
            // BW-4a②：回退改 delete(ids)+insert——纯 insert 在行已存在时产生同 id 重复行
            // （upsert 失败的常见态=实体已在），先删后插保持单行不变式
            log.warn("[MilvusStore] upsert 失败，回退 delete+insert: {}", e.getMessage());
            try {
                io.milvus.param.R<?> dr = client.delete(DeleteParam.newBuilder()
                        .withCollectionName(collection)
                        // CI-A2/E-150：裸拼 expr 收口经 builder（id in ["x"] ≡ id == "x" 单元素语义等价）
                        .withExpr(MilvusExprs.eq("id", docId))
                        .build());
                requireOk(dr, "delete");
            } catch (Exception de) {
                log.warn("[MilvusStore] 回退 delete 失败（继续尝试 insert）: {}", de.getMessage());
            }
            io.milvus.param.R<?> ir = client.insert(insertParam);
            requireOk(ir, "insert");
        }
    }

    /** CV-B2（#70）：SDK 结果收检——null/状态非 0 一律 IllegalStateException（msg 带状态与说明）。 */
    private static void requireOk(io.milvus.param.R<?> r, String action) {
        if (r == null || r.getStatus() == null || r.getStatus() != 0) {
            throw new IllegalStateException("milvus " + action + " failed: status="
                    + (r == null ? "null" : r.getStatus()) + ", msg="
                    + (r == null ? "" : r.getMessage()));
        }
    }

    /**
     * CK-E4：结构化双参检索面（注入面收口）——filterField/filterValue 经
     * {@link MilvusExprs#eq} 参数化构建（sanitize+MAX_VALUE_LENGTH 守卫内置）；
     * null/空白任一=无过滤（与原 expr 空白跳过语义等价）。新调用面禁用裸 expr 重载。
     */
    public List<SearchRow> search(String collection, List<Float> queryVector,
                                  String filterField, String filterValue,
                                  int topK, List<String> outFields, MetricType metric) {
        String expr = (filterField == null || filterField.isBlank()
                || filterValue == null || filterValue.isBlank())
                ? null : MilvusExprs.eq(filterField, filterValue);
        return doSearch(collection, queryVector, expr, topK, outFields, metric);
    }

    /** CL-C6-2③：结构化多对面（eq() 产物列表 join 合取）。
     *  null/空列表=无过滤（同裸面 null 语义）。 */
    public List<SearchRow> search(String collection, List<Float> queryVector,
                                  List<String> exprParts, int topK, List<String> outFields, MetricType metric) {
        String expr = (exprParts == null || exprParts.isEmpty())
                ? null : String.join(" && ", exprParts);
        return doSearch(collection, queryVector, expr, topK, outFields, metric);
    }

    /** 向量检索核心（CK-E4 收敛点：双参面/裸面/doSearch 单体=装箱/解析逻辑单源） */
    private List<SearchRow> doSearch(String collection, List<Float> queryVector, String expr,
                                     int topK, List<String> outFields, MetricType metric) {
        SearchParam.Builder builder = SearchParam.newBuilder()
                .withCollectionName(collection)
                .withVectorFieldName("vector")
                .withVectors(List.of(queryVector))
                .withTopK(topK)
                .withMetricType(metric)
                .withOutFields(outFields);
        if (expr != null && !expr.isBlank()) {
            builder.withExpr(expr);
        }
        if (efQuery > 0) {
            builder.withParams("{\"ef\":" + efQuery + "}");
        }
        SearchParam searchParam = builder.build();
        R<SearchResults> response = client.search(searchParam);
        if (response.getStatus() != R.Status.Success.getCode()) {
            log.error("[MilvusStore] 检索失败: {}", response.getMessage());
            return List.of();
        }
        SearchResultsWrapper wrapper = new SearchResultsWrapper(response.getData().getResults());
        List<SearchResultsWrapper.IDScore> scores = wrapper.getIDScore(0);
        List<SearchRow> out = new ArrayList<>(scores.size());
        for (SearchResultsWrapper.IDScore s : scores) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String f : outFields) {
                try {
                    fields.put(f, s.get(f));
                } catch (Exception ignored) {
                    fields.put(f, null);
                }
            }
            out.add(new SearchRow(s.getStrID(), s.getScore(), fields));
        }
        return out;
    }

    public record SearchRow(String id, float score, Map<String, Object> fields) {
    }

    /** CV-E2：Java 侧并列分确定性稳定排序（distance asc=score asc〔L2 低=近〕，id asc
     *  决胜；List.sort 稳定=同键原序保持）。静态=knn 消费面与测试共用。 */
    public static void stableTieBreak(List<SearchRow> rows) {
        rows.sort(java.util.Comparator.comparingDouble(SearchRow::score)
                .thenComparing(SearchRow::id));
    }
}
