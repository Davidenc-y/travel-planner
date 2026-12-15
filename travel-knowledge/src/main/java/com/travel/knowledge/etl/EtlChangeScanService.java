package com.travel.knowledge.etl;

import com.travel.common.entity.attraction.Attraction;
import com.agentic.framework.lock.annotation.LockStrategy;
import com.agentic.framework.lock.annotation.AgenticLock;
import com.agentic.framework.etl.config.AgenticEtlProperties;
import com.travel.knowledge.config.MilvusConfig;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.store.EsDocumentStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.index.query.QueryBuilders;
import org.elasticsearch.search.SearchHit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * RK-4：MySQL↔ES 内容 hash 对账扫描。默认关闭（载体键 travel.etl.change-scan.enabled 经
 * NamespaceBridge 三精确键重写投影至绑定键 agentic.etl.scan-enabled——CQ-A1 复权后链路成立），
 * 开启后按 interval-ms 调度对账，缺文档/hash 漂移的景点经 etlOne 重灌（同时刷新 ES+Milvus）。
 * 日志契约：[EtlChangeScan] scanned=… missing=… stale=… reindexed=…
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EtlChangeScanService {

    /** 与 AttractionEtlService.ES_INDEX 同值（该常量 private，本类零触碰既有类） */
    private static final String ES_INDEX = "attraction_index";


    private final AttractionEtlService etlService;
    private final AttractionMapper attractionMapper;   // MyBatis-Plus BaseMapper（selectList 现算侧）
    private final EsDocumentStore esDocumentStore;     // 既有封装，search(index, queryBuilder, size)
    /** BO-2b（E-103①/R6 异名对）：注入迁 AgenticEtlProperties（scanEnabled/scanBatchSize 语义映射）。 */
    private final AgenticEtlProperties properties;
    /** CE-D3：第三对照面（Milvus row_count；MilvusConfig 既有 bean）。 */
    private final io.milvus.client.MilvusServiceClient milvusClient;
    /** CI-A5：集合名经 MilvusConfig 单源（原 private 常量副本退役）。 */
    private final MilvusConfig milvusConfig;

    /** BD-2：防重锁名（SKIP_AFTER_RETRY+wait0=他实例在跑即本轮让位；缺省态 NoOp=现状等价） */
    static final String LOCK_ETL_SCAN = "job:etl-scan";

    @Scheduled(fixedDelayString =
            "#{ @'agentic.etl-com.agentic.framework.etl.config.AgenticEtlProperties'.scanIntervalMs }",
            initialDelayString =
            "#{ @'agentic.etl-com.agentic.framework.etl.config.AgenticEtlProperties'.scanInitialDelayMs }")
    @AgenticLock(name = LOCK_ETL_SCAN, strategy = LockStrategy.SKIP_AFTER_RETRY, waitSeconds = 0)
    public void scheduledScan() {
        if (!properties.isScanEnabled()) return;
        scan(properties.getScanBatchSize());
    }

    /** CV-B5（op2）：最近一轮扫描四计数（手动端点回显面；volatile=并发读安全）。 */
    private volatile int lastScanned;
    private volatile int lastMissing;
    private volatile int lastStale;

    public int lastScanned() {
        return lastScanned;
    }

    public int lastMissing() {
        return lastMissing;
    }

    public int lastStale() {
        return lastStale;
    }

    /** 返回成功重灌条数（供测试直调）。 */
    public int scan(int limit) {
        // 1. MySQL 全量先行（决定对照基数）；ES 取数覆盖整个对照基数（size=max(预算, 语料数)，
        //    取大避免 ES 分页截断导致误判 missing——审计修复 2026-09-20：原实现两侧各截前 limit 条，
        //    超出 limit 的语料永远对不上且两侧排序不保证对齐）
        List<com.travel.knowledge.view.AttractionView> attractions = attractionMapper.selectAllViews();
        Map<String, String> esHashes = new HashMap<>();
        // CV-B5（op1）：ES 文档 dbUpdatedAt 对照表（""=旧文档无该字段）
        Map<String, String> esDbUpdatedAt = new HashMap<>();
        try {
            int fetchSize = Math.max(limit, attractions.size());
            for (SearchHit hit : esDocumentStore.search(ES_INDEX, QueryBuilders.matchAllQuery(), fetchSize)) {
                Object hash = hit.getSourceAsMap().get("contentHash");
                if (hash != null) {
                    esHashes.put(hit.getId(), hash.toString());
                }
                // CV-B5（op1）：dbUpdatedAt 对照面（文档缺失该字段=旧文档→视为极旧=判 stale）
                Object dbUpd = hit.getSourceAsMap().get("dbUpdatedAt");
                if (dbUpd != null) {
                    esDbUpdatedAt.put(hit.getId(), dbUpd.toString());
                } else {
                    esDbUpdatedAt.put(hit.getId(), "");
                }
            }
        } catch (Exception e) {
            log.warn("[EtlChangeScan] ES 读取失败，本轮对账中止: {}", e.getMessage());
            return 0;
        }
        // CE-D3：第三对照面（观测性，不改变重灌计数语义）；CF-D3：漂移>1% 升格 id 级对账+定向重灌
        compareMilvusCount(attractions.size(), attractions);
        // 2. 全量对照（比较零成本，重灌才是成本）：ES 缺失 → missing；hash 不等 → stale；
        //    一致 → 保持。limit=单轮重灌预算，预算用尽后剩余缺失/漂移留待下轮确定性续灌（无游标，幂等收敛）
        int scanned = 0;
        int missing = 0;
        int stale = 0;
        int reindexed = 0;
        for (com.travel.knowledge.view.AttractionView attraction : attractions) {
            scanned++;
            String docId = String.valueOf(attraction.getId());
            String expected = AttractionEtlService.contentHashOf(etlService.buildContent(attraction));
            String esHash = esHashes.get(docId);
            boolean dbNewer = attraction.getUpdatedAt() != null && attraction.getUpdatedAt().toString()
                    .compareTo(esDbUpdatedAt.getOrDefault(docId, "")) > 0;
            if (esHash == null) {
                missing++;
            } else if (!esHash.equals(expected) || dbNewer) {
                // CV-B5（op1）：contentHash 不等 ∨ db.updated_at>es.dbUpdatedAt → stale（盲区取或）
                stale++;
            } else {
                continue;
            }
            if (reindexed >= limit) {
                continue;
            }
            // 3. 重灌走既有 etlOne（节流已内建）；异常逐条吞并计数（失败不计入 reindexed）
            try {
                if (etlService.etlOne(attraction) == ReindexOutcome.REINDEXED) {
                    reindexed++;
                }
            } catch (Exception e) {
                log.warn("[EtlChangeScan] 重灌失败吞并: id={} err={}", docId, e.getMessage());
            }
        }
        this.lastScanned = scanned;
        this.lastMissing = missing;
        this.lastStale = stale;
        log.info("[EtlChangeScan] scanned={} missing={} stale={} reindexed={}", scanned, missing, stale, reindexed);
        return reindexed;
    }

    /** CF-D3：id 级对账定向重灌单轮预算（剩余差异下轮确定性续灌，无游标幂等收敛） */
    static final int ID_RECONCILE_BUDGET = 500;

    /**
     * CE-D3（R2-3）：第三对照面——Milvus row_count vs MySQL count。差异&gt;1% 升格
     * {@link #reconcileMilvusIds} id 级对账（CF-D3 声明面）；SDK 形态不符/读取失败
     * fail-open 仅日志，禁卡死对账主链路。
     */
    private void compareMilvusCount(int mysqlCount, List<com.travel.knowledge.view.AttractionView> attractions) {
        try {
            io.milvus.param.R<io.milvus.grpc.GetCollectionStatisticsResponse> resp =
                    milvusClient.getCollectionStatistics(
                            io.milvus.param.collection.GetCollectionStatisticsParam.newBuilder()
                                    .withCollectionName(milvusConfig.collectionName()).build());
            if (resp.getStatus() != io.milvus.param.R.Status.Success.getCode() || resp.getData() == null) {
                log.warn("[EtlChangeScan] Milvus row_count 读取失败（status={}），跳过第三对照面", resp.getStatus());
                return;
            }
            long milvusCount = -1;
            for (io.milvus.grpc.KeyValuePair kv : resp.getData().getStatsList()) {
                if ("row_count".equals(kv.getKey())) {
                    milvusCount = Long.parseLong(kv.getValue());
                }
            }
            if (milvusCount < 0) {
                log.warn("[EtlChangeScan] Milvus row_count 键缺失，跳过第三对照面");
                return;
            }
            if (mysqlCount > 0 && Math.abs(milvusCount - mysqlCount) > mysqlCount * 0.01) {
                log.warn("[EtlChangeScan] Milvus↔MySQL 计数漂移>1%，进 id 级对账（CF-D3）: milvus={}, mysql={}",
                        milvusCount, mysqlCount);
                reconcileMilvusIds(attractions);
            }
        } catch (Exception e) {
            log.warn("[EtlChangeScan] Milvus 第三对照面失败（fail-open）: {}", e.getMessage());
        }
    }

    /**
     * CF-D3（R2-3 仓内首用）：id 级全量对账——Milvus query 全 id 集 vs MySQL id 集差集。
     * mysql-only（Milvus 缺行）定向 etlOne 重灌（复用既有单飞幂等，限批 {@link #ID_RECONCILE_BUDGET}/轮，
     * 剩余下轮续灌）；milvus-only（多余行）仅观测 WARN（删除面非本单元语义）。
     * SDK 形态不符/失败 fail-open WARN（R2-3 判例沿用），禁卡死对账主链路。
     */
    private void reconcileMilvusIds(List<com.travel.knowledge.view.AttractionView> attractions) {
        // CH-C3：offset 分页退役——Milvus 服务端 offset 窗口帽 16384（Agent C：CG-D3 offset
        // 分页对 >16384 语料第二页即失效=静默截断；SDK 2.3.4 无 QueryIterator，升 SDK 违反
        // 零新依赖红线）——改 expr 分桶枚举：id 首字符前缀十桶（0-9，doc id 为十进制数字串），
        // 桶内单页拉满（无 offset=首窗口语义内），桶间不重叠=并集即全量；桶饱和（≥16384）
        // 告警守卫=语料超帽风险显式化。现状 2740 语料下收集面与旧实现逐字节等价。
        java.util.Set<String> milvusIds = new java.util.HashSet<>();
        try {
            int failures = bucketedIdScan(milvusIds);
            if (failures >= BUCKET_COUNT && milvusIds.isEmpty()) {
                log.warn("[EtlChangeScan] id 级对账 {} 桶全部失败，本轮降级仅计数面", failures);
                return;
            }
            // SDK 形态不符（全桶成功但空集=id 字段名/类型漂移）——降级 WARN，本轮不重灌（CF-D3 语义保留）
            if (failures == 0 && milvusIds.isEmpty()) {
                log.warn("[EtlChangeScan] id 级对账 id 字段解析为空集（SDK 形态不符降级），本轮不重灌");
                return;
            }
        } catch (Exception e) {
            log.warn("[EtlChangeScan] id 级对账失败（fail-open）: {}", e.getMessage());
            return;
        }
        java.util.Set<String> mysqlIds = new java.util.HashSet<>();
        for (com.travel.knowledge.view.AttractionView a : attractions) {
            mysqlIds.add(String.valueOf(a.getId()));
        }
        int rehydrated = 0;
        int missingTotal = 0;
        for (com.travel.knowledge.view.AttractionView a : attractions) {
            String docId = String.valueOf(a.getId());
            if (milvusIds.contains(docId)) {
                continue;
            }
            missingTotal++;
            if (rehydrated >= ID_RECONCILE_BUDGET) {
                continue;
            }
            try {
                if (etlService.etlOne(a) == ReindexOutcome.REINDEXED) {
                    rehydrated++;
                }
            } catch (Exception e) {
                log.warn("[EtlChangeScan] id 级对账重灌失败吞并: id={} err={}", docId, e.getMessage());
            }
        }
        int extra = 0;
        for (String id : milvusIds) {
            if (!mysqlIds.contains(id)) {
                extra++;
            }
        }
        log.warn("[EtlChangeScan] id 级对账: mysql={} milvus={} missing={} extra={} 重灌={}（限批 {}，剩余下轮续灌）",
                mysqlIds.size(), milvusIds.size(), missingTotal, extra, rehydrated, ID_RECONCILE_BUDGET);
    }
    /** CH-C3：分桶数（doc id 为十进制数字串→首字符 0-9 十桶）。 */
    static final int BUCKET_COUNT = 10;

    /** CH-C3：Milvus query 单窗口帽（服务端 offset/limit 窗口语义；桶饱和告警阈值）。 */
    static final long BUCKET_PAGE = 16384L;

    /**
     * CH-C3：expr 分桶全量 id 收集（可测抽取面——queryFn 由测试注入模拟语料）。
     * 桶失败/异常 fail-open 计数续扫（保留已收面）；返回失败桶数。
     */
    static int bucketedIdScan(java.util.Set<String> milvusIds,
            java.util.function.Function<String, io.milvus.param.R<io.milvus.grpc.QueryResults>> queryFn,
            org.slf4j.Logger log) {
        int failures = 0;
        for (char c = '0'; c < '0' + BUCKET_COUNT; c++) {
            // CJ-C4：桶前缀常量同样过 MilvusExprs.sanitize（"唯一入口"不变式——
            // Milvus 表达式内插值禁裸拼，ContextRetriever FQCN 面同款）
            String expr = "id like \"" + com.agentic.framework.rag.support.query.MilvusExprs
                    .sanitize("id", String.valueOf(c)) + "%\"";
            try {
                io.milvus.param.R<io.milvus.grpc.QueryResults> resp = queryFn.apply(expr);
                if (resp.getStatus() != io.milvus.param.R.Status.Success.getCode() || resp.getData() == null) {
                    log.warn("[EtlChangeScan] id 级对账桶失败（expr={}，status={}），fail-open 续扫", expr, resp.getStatus());
                    failures++;
                    continue;
                }
                int before = milvusIds.size();
                for (io.milvus.grpc.FieldData field : resp.getData().getFieldsDataList()) {
                    if ("id".equals(field.getFieldName())
                            && field.hasScalars() && field.getScalars().hasStringData()) {
                        milvusIds.addAll(field.getScalars().getStringData().getDataList());
                    }
                }
                int got = milvusIds.size() - before;
                if (got >= BUCKET_PAGE) {
                    log.warn("[EtlChangeScan] id 级对账桶饱和（expr={}，rows={}≥{}）——语料超帽风险显式化", expr, got, BUCKET_PAGE);
                }
            } catch (Exception e) {
                log.warn("[EtlChangeScan] id 级对账桶异常（expr={}）：{}", expr, e.getMessage());
                failures++;
            }
        }
        return failures;
    }

    /** 生产包装：queryFn 绑定 milvusClient（expr 分桶，limit=窗口帽、无 offset）。 */
    private int bucketedIdScan(java.util.Set<String> milvusIds) {
        return bucketedIdScan(milvusIds, expr -> milvusClient.query(
                io.milvus.param.dml.QueryParam.newBuilder()
                        .withCollectionName(milvusConfig.collectionName())
                        .withExpr(expr)
                        .withOutFields(java.util.List.of("id"))
                        .withLimit(BUCKET_PAGE)
                        .build()), log);
    }

}
