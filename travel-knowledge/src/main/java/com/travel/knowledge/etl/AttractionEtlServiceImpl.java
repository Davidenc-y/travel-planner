package com.travel.knowledge.etl;

import com.travel.common.entity.attraction.Attraction;
import com.travel.common.util.JsonUtils;
import com.agentic.framework.core.guard.RateLimiter;
import com.travel.knowledge.config.EtlProperties;
import com.travel.knowledge.config.MilvusConfig;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.store.EsDocumentStore;
import com.travel.knowledge.store.MilvusVectorStore;
import io.milvus.client.MilvusServiceClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import com.agentic.framework.core.exec.AgenticExecutors;

/**
 * 景点 ETL 管道服务
 *
 * <p>数据流向：MySQL → Embedding → Milvus + ES 双写</p>
 *
 * <pre>
 * 1. 查询 MySQL 未索引景点（indexed=0）
 * 2. 每个景点：
 *    a. 构建内容文本（name + city + type + description + ...）
 *    b. EmbeddingModel 生成向量
 *    c. 写入 Milvus（向量 + metadata）
 *    d. 写入 ES（全文索引）
 *    e. 更新 MySQL indexed=1
 * 3. 返回成功统计
 * </pre>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
@SuppressWarnings("deprecation")
public class AttractionEtlServiceImpl implements AttractionEtlService {

    private static final String ES_INDEX = "attraction_index";

    private final AttractionMapper attractionMapper;
    private final EmbeddingModel embeddingModel;
    private final MilvusVectorStore milvusStore;
    private final EsDocumentStore esStore;
    private final EtlProperties etlProps;
    /** CI-A5：集合名经 MilvusConfig 单源（原 private 常量副本退役）。 */
    private final MilvusConfig milvusConfig;
    private final Semaphore etlGate;
    private final RateLimiter embeddingLimiter;
    /** CN-F10：Embedding 节流（框架 RequestThrottle 组合——间隔=1000/qps ms；构造器初始化）。 */
    private final com.agentic.framework.core.guard.RequestThrottle embeddingThrottle;

    /** CC-2b：per-id in-flight 单飞表——同 id 并发 reindexOne 阻塞等待首个完成（幂等重入；
     * 完成即移除，仅去重并发窗口不跨调用去重=串行语义不变） */
    private final ConcurrentHashMap<Long, CompletableFuture<ReindexOutcome>> inFlightReindex =
            new ConcurrentHashMap<>();

    public AttractionEtlServiceImpl(AttractionMapper attractionMapper, EmbeddingModel embeddingModel,
                                MilvusVectorStore milvusStore, EsDocumentStore esStore,
                                EtlProperties etlProps, MilvusConfig milvusConfig) {
        this.attractionMapper = attractionMapper;
        this.embeddingModel = embeddingModel;
        this.milvusStore = milvusStore;
        this.esStore = esStore;
        this.etlProps = etlProps;
        this.milvusConfig = milvusConfig;
        this.etlGate = new Semaphore(Math.max(1, Math.min(etlProps.getParallelism(), 8)));
        this.embeddingLimiter = new RateLimiter(Math.max(1, etlProps.getEmbeddingQps() * 60));
        // CN-F10：节流间隔=1000/qps ms（下限 200ms；与原手写面 interval 语义一致）
        this.embeddingThrottle = new com.agentic.framework.core.guard.RequestThrottle(
                Math.max(200L, 1000L / Math.max(1, etlProps.getEmbeddingQps())), 0L, 0L);
    }

    /**
     * DG-3c：按事件重索引入口（outbox/Stream 兜底一致性通道）。
     * 重复索引幂等：etlOne 内部按 attractionId upsert ES/Milvus。目标不存在返回 false（消费端按已处理 ACK）。
     *
     * <p>CC-2b：reindexOne 入口 per-id 单飞（R2-1 实锚两路并发可达=Stream 消费端与本类
     * 异步增量路径对同一 attractionId）——同 id 并发调用阻塞等待首个完成并复用其结果
     * （幂等重入）；首个完成后移除表项，后续调用重新执行（仅去重并发窗口，串行语义不变）。</p>
     *
     * @return REINDEXED=已重索引；TARGET_MISSING=目标不存在；FAILED=ETL 失败（CV-B1 三态）
     */
    public ReindexOutcome reindexOne(Long attractionId) {
        com.travel.knowledge.view.AttractionView a = attractionMapper.selectViewById(attractionId);
        if (a == null) {
            log.warn("[EtlOutbox] 重索引发现景点不存在（事件视为已处理）: id={}", attractionId);
            return ReindexOutcome.TARGET_MISSING;
        }
        CompletableFuture<ReindexOutcome> myFlight = new CompletableFuture<>();
        CompletableFuture<ReindexOutcome> leader =
                inFlightReindex.computeIfAbsent(attractionId, k -> myFlight);
        if (leader != myFlight) {
            try {
                return leader.join(); // CC-2b 幂等重入：阻塞等待首个完成并复用结果
            } catch (RuntimeException e) {
                log.debug("[ETL] 单飞领导异常完成，回退本地执行: id={}", attractionId);
            }
        }
        try {
            ReindexOutcome outcome = etlOne(a);
            myFlight.complete(outcome);
            return outcome;
        } finally {
            // 先 complete 后移除：等待方永远看到已完成 future；移除仅豁免本窗口
            inFlightReindex.remove(attractionId, myFlight);
        }
    }

    /**
     * F119：并行 ETL 批次（虚拟线程 + 有界信号量 + Embedding 全局节流）。
     * 行间相互独立、客户端均线程安全；单行失败保持 indexed=0 由定时 ETL 兜底。
     *
     * @return 成功条数
     */
    public int etlBatch(List<com.travel.knowledge.view.AttractionView> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        long t0 = System.currentTimeMillis();
        ExecutorService exec = AgenticExecutors.createVirtual("knowledge-etl-batch");
        List<Future<ReindexOutcome>> futures = new ArrayList<>(rows.size());
        for (com.travel.knowledge.view.AttractionView a : rows) {
            futures.add(exec.submit(() -> etlOneGuarded(a)));
        }
        int success = 0;
        int fail = 0;
        try {
            for (Future<ReindexOutcome> f : futures) {
                try {
                    if (f.get() == ReindexOutcome.REINDEXED) {
                        success++;
                    } else {
                        fail++;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail++;
                } catch (ExecutionException e) {
                    log.warn("[ETL] 并行任务异常: {}",
                            e.getCause() == null ? e : e.getCause().getMessage());
                    fail++;
                }
            }
        } finally {
            exec.shutdown();
        }
        log.info("[ETL] 批次完成: 总计={}, 成功={}, 失败={}, 并行={}, 耗时={}ms",
                rows.size(), success, fail, etlProps.getParallelism(),
                System.currentTimeMillis() - t0);
        return success;
    }

    /**
     * 全量 ETL：处理所有未索引景点
     *
     * @return 成功处理数量
     */
    public int etlAll() {
        List<com.travel.knowledge.view.AttractionView> all = attractionMapper.selectAllViews();
        log.info("开始全量 ETL, 共 {} 条景点", all.size());
        return processBatch(all);
    }

    /**
     * 增量 ETL：仅处理未索引景点
     *
     * @return 成功处理数量
     */
    public int etlUnindexed() {
        List<com.travel.knowledge.view.AttractionView> unindexed = attractionMapper.findUnindexed(etlProps.getBatchSize());
        log.info("开始增量 ETL, 共 {} 条未索引景点", unindexed.size());
        return processBatch(unindexed);
    }

    /**
     * 单条 ETL：处理指定景点
     *
     * @param attraction 景点实体
     * @return 是否成功
     */
    public ReindexOutcome etlOne(com.travel.knowledge.view.AttractionView attraction) {
        try {
            String content = buildContent(attraction);
            String docId = String.valueOf(attraction.getId());

            // 1. 生成 Embedding
            var embedResponse = embeddingModel.embedForResponse(List.of(content));
            float[] vector = embedResponse.getResults().get(0).getOutput();

            // 2. 写入 Milvus
            insertToMilvus(docId, vector, attraction);

            // 3. 写入 ES
            insertToEs(docId, attraction, content);

            // 4. 标记 MySQL 已索引
            attractionMapper.markIndexed(attraction.getId());

            log.debug("ETL 成功: id={}, name={}", attraction.getId(), attraction.getName());
            return ReindexOutcome.REINDEXED;

        } catch (Exception e) {
            log.error("ETL 失败: id={}, name={}, error={}",
                    attraction.getId(), attraction.getName(), e.getMessage());
            return ReindexOutcome.FAILED;
        }
    }

    /**
     * 定时增量 ETL（每天凌晨 3 点）
     */
    /** CX-F2 op3：定时 ETL 总开关（默认 true=旧行为；false=完全关闭） */
    @org.springframework.beans.factory.annotation.Value("${travel.etl.scheduled-enabled:true}")
    private boolean scheduledEnabled = true;

    @Scheduled(cron = "${travel.etl.schedule-cron:0 0 3 * * ?}")
    // CX-F2 op3：多实例调度锁（同仓判例 EtlChangeScanService/CrawlScheduler——
    // SKIP_AFTER_RETRY+waitSeconds=0=抢不到即跳过本轮）
    @com.agentic.framework.lock.annotation.AgenticLock(
            name = "'etl:scheduled'", strategy = com.agentic.framework.lock.annotation.LockStrategy.SKIP_AFTER_RETRY,
            waitSeconds = 0)
    public void scheduledEtl() {
        if (!scheduledEnabled) {
            log.info("定时 ETL 关闭（travel.etl.scheduled-enabled=false）");
            return;
        }
        log.info("定时 ETL 触发");
        int count = etlUnindexed();
        log.info("定时 ETL 完成: 处理 {} 条", count);
    }

    /**
     * 获取 ETL 统计信息
     */
    public Map<String, Object> getStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", attractionMapper.countAll());
        stats.put("indexed", attractionMapper.countIndexed());
        stats.put("unindexed", attractionMapper.countAll() - attractionMapper.countIndexed());
        return stats;
    }

    // ==================== 内部方法 ====================

    private int processBatch(List<com.travel.knowledge.view.AttractionView> attractions) {
        return etlBatch(attractions);
    }

    /** 信号量 + Embedding 节流 + 单条 ETL（F119） */
    private ReindexOutcome etlOneGuarded(com.travel.knowledge.view.AttractionView a) {
        try {
            etlGate.acquire();
            try {
                paceEmbedding();
                return etlOne(a);
            } finally {
                etlGate.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[ETL] 中断: id={}", a.getId());
            return ReindexOutcome.FAILED;
        }
    }

    /**
     * 全局 Embedding 节流：按 embeddingQps 保证相邻两次调用最小间隔
     * （防 DashScope 并发 429；QPS=4 → 250ms 间隔，可配）。
     */
    /**
     * CN-F10：Embedding 节流（框架 RequestThrottle.waitIfNeeded 组合）。
     * 语义披露：原手写面 deadline 超时降级放行 retired（QPS≥1 时间隔≤1s，
     * timeoutMs 面=ETL 批超时通常远大于间隔——降级面极少触达；差异如实披露）。
     */
    private void paceEmbedding() {
        embeddingThrottle.waitIfNeeded();
    }

    /**
     * 构建景点内容文本（用于 Embedding）
     */
    public String buildContent(com.travel.knowledge.view.AttractionView a) {
        return String.format("""
                名称：%s
                城市：%s
                类型：%s
                描述：%s
                地址：%s
                开放时间：%s
                门票：%s 元
                评分：%s
                推荐时长：%s
                标签：%s""",
                a.getName(), a.getCity(), a.getType(), a.getDescription(),
                a.getAddress(), a.getOpenHours(), a.getTicketPrice(),
                a.getRating(), a.getRecommendedDuration(), a.getTags());
    }

    /** RK-4：ETL 内容指纹（与 buildContent 同基准），写入 ES 动态字段 contentHash 供变更对账。 */
    public static String contentHashOf(String content) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 写入 Milvus 向量库
     */
    private void insertToMilvus(String docId, float[] vector, com.travel.knowledge.view.AttractionView a) {
        List<String> tags = JsonUtils.parseList(a.getTags(), String.class);
        // M3-3：统一经 MilvusVectorStore 写入（装箱/upsert/回退语义封装）
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("name", a.getName());
        meta.put("city", a.getCity());
        meta.put("type", a.getType());
        meta.put("tags", a.getTags());
        // F32 语义保持：rating/ticketPrice 为 Float；free_entry 为 Long
        meta.put("rating", a.getRating() != null ? a.getRating().floatValue() : 0.0f);
        meta.put("ticketPrice", a.getTicketPrice() != null ? a.getTicketPrice().floatValue() : 0.0f);
        meta.put("free_entry", a.getFreeEntry() != null ? a.getFreeEntry().longValue() : 0L);
        meta.put("createdAt", a.getCreatedAt() != null ? a.getCreatedAt().toString() : "");
        meta.put("imageUrl", a.getImageUrl() == null ? "" : a.getImageUrl());
        // F-1（P0）：写入 source 权威度标记，与 MR2 重灌脚本口径一致
        meta.put("source", mapSource(a.getSource()));
        milvusStore.upsert(milvusConfig.collectionName(), docId, MilvusVectorStore.box(vector), meta);
        log.debug("Milvus 写入成功: id={}", docId);
    }

    /**
     * 写入 Elasticsearch 全文索引
     */
    private void insertToEs(String docId, com.travel.knowledge.view.AttractionView a, String content) throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", docId);
        doc.put("name", a.getName());
        doc.put("city", a.getCity());
        doc.put("type", a.getType());
        doc.put("description", a.getDescription());
        doc.put("tags", JsonUtils.parseList(a.getTags(), String.class));
        doc.put("rating", a.getRating() != null ? a.getRating().doubleValue() : 0.0);
        doc.put("ticketPrice", a.getTicketPrice() != null ? a.getTicketPrice().doubleValue() : 0.0);
        // F44/P3：free_entry 入 ES（integer），供检索侧 freeOnly 过滤。
        doc.put("free_entry", a.getFreeEntry() != null ? a.getFreeEntry() : 0);
        doc.put("createdAt", a.getCreatedAt() != null ? a.getCreatedAt().toString() : "");
        // F121/P1：图片 URL 入 ES（供 BM25/Naive 路检索结果带图）
        doc.put("imageUrl", a.getImageUrl() == null ? "" : a.getImageUrl());
        // F-1（P0）：写入 source 权威度标记，与 MR2 重灌脚本口径一致
        doc.put("source", mapSource(a.getSource()));
        // RK-4：内容指纹入 ES（Milvus 不加字段——collection 无法加列，重灌时由 etlOne 一并刷新）
        doc.put("contentHash", contentHashOf(content));
        // CV-B5（op1）：DB 更新时刻入 ES（任意列变更自动刷新——contentHash 覆盖不到的
        // 纯更新/直改列面盲区修复；ES mapping dynamic 默认开=动态字段与 contentHash 同面）
        doc.put("dbUpdatedAt", a.getUpdatedAt() != null ? a.getUpdatedAt().toString() : "");

        // M3-3：统一经 EsDocumentStore 写入
        esStore.index(ES_INDEX, docId, doc);
        log.debug("ES 写入成功: id={}", docId);
    }

    /**
     * F-1（P0）：source 权威度映射——amap/manual 原样保留，mock 等其余取值归一为
     * web_enrich，空/null 兜底 web_enrich；与 MR2-2/MR2-3 重灌脚本口径逐字一致。
     */
    private String mapSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return "web_enrich";
        }
        return switch (raw) {
            case "amap", "manual" -> raw;
            default -> "web_enrich";
        };
    }
}
