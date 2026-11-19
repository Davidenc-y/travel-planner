package com.travel.knowledge.memory;

import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.index.reindex.DeleteByQueryRequest;
import org.elasticsearch.index.reindex.BulkByScrollResponse;
import org.elasticsearch.client.RequestOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.milvus.param.dml.DeleteParam;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * CJ-E1：session_context 保留期清扫（P2 空间回收）——双侧直删（R3 v3 设计）。
 *
 * <p>键 {@code travel.rag.session-context.retention-days}（默认 <b>0=关</b>，回滚态即默认）；
 * &gt;0 时每日 03:47（避开整点）扫一轮：cutoff=now-retentionDays 按库内同构格式
 * {@code yyyy-MM-dd'T'HH:mm:ss}（写入链 SessionKnowledgeWriter:38 ISO 定宽，字典序比较正确；
 * 预检=样本格式一致性，混格式=P0 上报流）生成；ES deleteByQuery(session_context, range
 * createdAt &lt; cutoff, batchSize 500) + Milvus delete(expr createdAt &lt; "cutoff"——VarChar
 * 字典序，常量入参过 MilvusExprs 形 API)；两侧计数对账日志，单轮上限 5000 文档防洪。
 * 建议值 30d；实跑=审计段（先 dry 统计各龄段条数）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
public class SessionContextRetentionJob {

    private static final String COLLECTION = "session_context";
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final int SINGLE_ROUND_CAP = 5000;

    private SessionContextRetentionProperties retentionProperties;

    /** CK-C4：属性注入（optional=直构路径缺省 0 关闭态）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRetentionProperties(SessionContextRetentionProperties retentionProperties) {
        this.retentionProperties = retentionProperties;
    }

    private final org.elasticsearch.client.RestHighLevelClient esClient;
    private final io.milvus.client.MilvusServiceClient milvusClient;

    /** CK-C4：保留天数热更面——@Value 字段退役，读 SessionContextRetentionProperties（逐调用读）。 */
    private int retentionDays() {
        return retentionProperties == null ? 0 : retentionProperties.getRetentionDays();
    }

    public SessionContextRetentionJob(org.elasticsearch.client.RestHighLevelClient esClient,
                                      io.milvus.client.MilvusServiceClient milvusClient) {
        this.esClient = esClient;
        this.milvusClient = milvusClient;
        // 直构路径：字段保持 null→retentionDays()=0 关闭态（Spring 装配经 optional setter 覆盖）
    }

    /** 键覆盖面（单测直设）。 */
    void setRetentionDays(int days) {
        // CK-C4：单测直设面改经 properties（直构路径惰性兜底=null→新建零破坏，R20 判例族）
        if (this.retentionProperties == null) {
            this.retentionProperties = new SessionContextRetentionProperties();
        }
        this.retentionProperties.setRetentionDays(days);
    }

    /** cutoff 生成（包级可见=单测同构断言面）。 */
    static String cutoffFor(int retentionDays, LocalDateTime now) {
        return now.minusDays(retentionDays).format(ISO);
    }

    /** Milvus expr（包级可见=单测断言面；常量入参过 builder 形 sanitize——E-148 唯一入口不变式）。
     *  CQ-C3 备注：即方案所称 cutoff→Milvus expr 纯构造面（buildMilvusDeleteExpr 同义位）。 */
    static String milvusExpr(String cutoff) {
        return "createdAt < \"" + com.agentic.framework.rag.support.query.MilvusExprs
                .sanitize("createdAt", cutoff) + "\"";
    }

    /** CQ-C3：ES 删除请求构造纯函数（包级可见=单测断言面；零行为迁移——sweepEs 原内联块平移）。
     *  range createdAt < cutoff（严格小于=字典序排他上界）+ batchSize 500 + 单轮帽 5000。 */
    static DeleteByQueryRequest buildEsDeleteQuery(String cutoff) {
        DeleteByQueryRequest request = new DeleteByQueryRequest(COLLECTION);
        request.setQuery(org.elasticsearch.index.query.QueryBuilders
                .rangeQuery("createdAt").lt(cutoff));
        request.setBatchSize(500);
        request.setMaxDocs(SINGLE_ROUND_CAP);
        return request;
    }

    /** 每日 03:47（避开整点）；retention-days<=0 时零行为（默认关=回退态）。 */
    @Scheduled(cron = "0 47 3 * * ?")
    public void sweep() {
        if (retentionDays() <= 0) {
            return;
        }
        int days = retentionDays();
        String cutoff = cutoffFor(days, LocalDateTime.now());
        long esDeleted = sweepEs(cutoff);
        long milvusDeleted = sweepMilvus(cutoff);
        log.info("[SessionContextRetention] 清扫完成: retentionDays={}, cutoff={}, esDeleted={}, milvusDeleted={}（对账差值=双侧各自审计面）",
                days, cutoff, esDeleted, milvusDeleted);
    }

    /** ES 面：range createdAt < cutoff，batchSize 500，单轮上限防洪（请求构造=buildEsDeleteQuery 纯函数）。 */
    long sweepEs(String cutoff) {
        try {
            DeleteByQueryRequest request = buildEsDeleteQuery(cutoff);
            BulkByScrollResponse response = esClient.deleteByQuery(request, RequestOptions.DEFAULT);
            long deleted = response == null ? 0 : response.getDeleted();
            log.info("[SessionContextRetention] ES 删除: cutoff={}, deleted={}", cutoff, deleted);
            return deleted;
        } catch (Exception e) {
            log.warn("[SessionContextRetention] ES 清扫失败（fail-open 下一轮重试）: {}", e.getMessage());
            return -1;
        }
    }

    /** Milvus 面：expr createdAt < "cutoff"（VarChar 字典序），delete 常量入参过 sanitize。 */
    long sweepMilvus(String cutoff) {
        try {
            String expr = milvusExpr(cutoff);
            io.milvus.param.R<io.milvus.grpc.MutationResult> resp = milvusClient.delete(
                    DeleteParam.newBuilder().withCollectionName(COLLECTION).withExpr(expr).build());
            long deleted = resp == null || resp.getData() == null
                    ? -1 : resp.getData().getDeleteCnt();
            log.info("[SessionContextRetention] Milvus 删除: cutoff={}, expr={}, deleted={}", cutoff, expr, deleted);
            return deleted;
        } catch (Exception e) {
            log.warn("[SessionContextRetention] Milvus 清扫失败（fail-open 下一轮重试）: {}", e.getMessage());
            return -1;
        }
    }
}
