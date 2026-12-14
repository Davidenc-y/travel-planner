package com.travel.knowledge.controller;

import com.agentic.framework.cache.core.RedisResultCache;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.result.R;
import com.travel.knowledge.etl.AttractionEtlService;
import com.agentic.framework.cache.core.RedisKeyRegistry;
import com.agentic.framework.etl.core.CacheInvalidationContract;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.service.AttractionService;
import com.travel.knowledge.service.AttractionImportService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletResponse;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ETL 管理接口
 *
 * <p>提供 ETL 触发、统计、数据导入等管理端点。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/etl")
public class EtlController {

    private final AttractionEtlService etlService;
    private final AttractionImportService importService;
    private final AttractionMapper attractionMapper;
    private final AttractionService attractionService;
    /** AP-A5a：city-counts 缓存失效广播发布端（契约=CacheInvalidationContract，P0㉖ 逐字冻结） */
    private final StringRedisTemplate redisTemplate;
    private final org.springframework.core.env.Environment environment;
    /** BB-2：attraction 结果缓存（keyPrefix travel:attr:，与 AttractionService 同前缀共享失效链） */
    private final RedisResultCache attractionCache;
    /** CK-B7b（K-11/G-42）：全量重建后压实钩子依赖（client+集合名单源 CI-A5 bean 面） */
    private final io.milvus.client.MilvusServiceClient milvusClient;
    private final com.travel.knowledge.config.MilvusConfig milvusConfig;

    /** CV-B3（op4）：任务进度面（内部端点查询）。 */
    private final com.travel.knowledge.etl.EtlTaskService etlTaskService;

    /** CV-B4（op3）：管理编辑服务（内部写端点）。 */
    private final com.travel.knowledge.service.AttractionAdminService attractionAdminService;

    /** CV-B5（op2/op3）：变更扫描服务 + 手动开关配置（Milvus 客户端已注入）。 */
    private final com.travel.knowledge.etl.EtlChangeScanService etlChangeScanService;
    private final com.travel.knowledge.config.EtlProperties etlProperties;

    /** CV-B5（op3）：三库对账服务。 */
    private final com.travel.knowledge.service.StorageConsistencyService storageConsistencyService;

    /** CY 实弹 L8：补算任务的类型名——受 t_etl_task.task_type VARCHAR(16) 约束（不得超过 16 字符）。 */
    public static final String BACKFILL_OPEN_HOURS_NORM_TASK_TYPE = "BACKFILL";

    /** CY-C1b：开放时间规范化补算任务（字段注入不改构造器=既有测试构造点零改动）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.etl.OpenHoursNormBackfillTask openHoursNormBackfillTask;

    /** CK-B7b：压实开关（travel.etl.post-reindex-compaction.enabled，committed true；
     *  回退 false=零压实；失败 fail-soft 仅 WARN）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.etl.post-reindex-compaction.enabled:true}")
    private boolean postReindexCompactionEnabled = true;

    public EtlController(AttractionEtlService etlService,
                         AttractionImportService importService,
                         AttractionMapper attractionMapper,
                         AttractionService attractionService,
                         StringRedisTemplate redisTemplate,
                         org.springframework.core.env.Environment environment,
                         io.milvus.client.MilvusServiceClient milvusClient,
                         com.travel.knowledge.config.MilvusConfig milvusConfig,
                         com.travel.knowledge.etl.EtlTaskService etlTaskService,
                         com.travel.knowledge.service.AttractionAdminService attractionAdminService,
                         com.travel.knowledge.etl.EtlChangeScanService etlChangeScanService,
                         com.travel.knowledge.config.EtlProperties etlProperties,
                         com.travel.knowledge.service.StorageConsistencyService storageConsistencyService) {
        this.etlService = etlService;
        this.importService = importService;
        this.attractionMapper = attractionMapper;
        this.attractionService = attractionService;
        this.redisTemplate = redisTemplate;
        this.environment = environment;
        this.attractionCache = new RedisResultCache(redisTemplate, com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:");
        this.milvusClient = milvusClient;
        this.milvusConfig = milvusConfig;
        this.etlTaskService = etlTaskService;
        this.attractionAdminService = attractionAdminService;
        this.etlChangeScanService = etlChangeScanService;
        this.etlProperties = etlProperties;
        this.storageConsistencyService = storageConsistencyService;
    }

    /**
     * 全量 ETL：处理所有景点（含已索引的会重新写入）
     *
     * <p>使用场景：Milvus/ES 数据丢失后重建。</p>
     */
    @PostMapping("/all")
    public R<Integer> etlAll() {
        log.info("触发全量 ETL");
        int count = etlService.etlAll();
        // CK-B7b（K-11/G-42）：全量重建完成点压实钩子（仅 /all 端点；禁 ReindexEtlChannel/
        // EtlChangeScanService 每轮——逐条/每轮压实=浪费且与扫描幂等收敛冲突）；fail-soft
        manualCompactIfEnabled();
        // AP-A5a（GP-5）：全量导入成功→广播 city-counts 失效（planning CityCorpusCache 即时失效）
        publishCityCountsInvalidation();
        // BB-2：ETL 写点→attraction 缓存失效（追加不替换，P0-⑷）
        attractionCache.evict("cities");
        // 城市坐标按需失效——四问复审修正：keys() 改 SCAN（与 BB-5 AdminCacheController 同口径，
        // 防 KEYS 阻塞 Redis 主线程；量级 <100 键微秒级，但统一模式防未来量级增长时踩坑）
        try (org.springframework.data.redis.core.Cursor<String> cursor = redisTemplate.scan(
                org.springframework.data.redis.core.ScanOptions.scanOptions()
                        .match(com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:coords:*").count(100).build())) {
            java.util.List<String> keys = new java.util.ArrayList<>();
            while (cursor.hasNext()) keys.add(cursor.next());
            if (!keys.isEmpty()) redisTemplate.delete(keys);
        } catch (Exception e) {
            // P0-⑴ fail-open：Redis 异常/scan 空 仅 WARN 跳过，ETL 主链路零阻断（与广播同口径）
            log.warn("coords 缓存 SCAN 失效跳过（fail-open）: {}", String.valueOf(e));
        }
        return R.ok(count);
    }

    /** CK-B7b：全量重建后手动压实（SDK 2.3.4 manualCompact javap 预验；fail-soft WARN）。 */
    private void manualCompactIfEnabled() {
        if (!postReindexCompactionEnabled) {
            return;
        }
        try {
            var resp = milvusClient.manualCompact(
                    io.milvus.param.control.ManualCompactParam.newBuilder()
                            .withCollectionName(milvusConfig.collectionName()).build());
            log.info("[EtlCompact] 全量重建后手动压实触发: collection={}, status={}",
                    milvusConfig.collectionName(), resp.getStatus());
        } catch (Exception e) {
            log.warn("[EtlCompact] 压实失败（fail-soft 仅 WARN，不阻断 ETL 响应）: {}",
                    String.valueOf(e));
        }
    }

    /**
     * 增量 ETL：仅处理未索引景点
     *
     * <p>使用场景：新增景点后同步到 Milvus + ES。</p>
     */
    /**
     * CV-B3（op4）：任务进度查询（internal-token 保护前缀 /api/v1/etl/** 内）；
     * 不存在返回 R.fail(40404)（查无此任务）。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tasks/{taskId}")
    public R<EtlTaskView> getTask(@org.springframework.web.bind.annotation.PathVariable String taskId) {
        com.travel.knowledge.entity.EtlTask task = etlTaskService.get(taskId);
        if (task == null) {
            // CW-D3：不存在的码位归位 TASK_NOT_FOUND(40405)
            return R.fail(com.travel.common.exception.ErrorCode.TASK_NOT_FOUND.getCode(),
                    "任务不存在: " + taskId);
        }
        return R.ok(new EtlTaskView(task.getTaskId(), task.getTaskType(), task.getStatus(),
                task.getTotal(), task.getDone(), task.getFailed(), task.getError(),
                task.getErrorCode(), task.getUserMessage(), task.getStage(),
                task.getTargetType(), task.getTargetId(),
                task.getCreatedAt(), task.getUpdatedAt(), task.getFinishedAt()));
    }

    /**
     * CW-D2b：任务中心列表（internal-token 保护前缀 /api/v1/etl/** 内；分页+过滤）。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tasks")
    public R<com.travel.knowledge.dto.TaskPage> listTasks(
            @org.springframework.web.bind.annotation.ModelAttribute com.travel.knowledge.dto.TaskQuery q) {
        return R.ok(etlTaskService.page(q));
    }

    /**
     * CV-B5（op2）：手动触发变更扫描（#37；internal-token 前缀内）。
     * limit 钳 [1,2000]（null/超出按边界取值）；开关关=40307。
     */
    @org.springframework.web.bind.annotation.PostMapping("/scan")
    public R<Map<String, Object>> manualScan(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "500") Integer limit) {
        if (!etlProperties.isScanManualEnabled()) {
            return R.fail(40307, "手动扫描未启用");
        }
        int clamped = Math.max(1, Math.min(limit == null ? 500 : limit, 2000));
        int reindexed = etlChangeScanService.scan(clamped);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("scanned", etlChangeScanService.lastScanned());
        body.put("missing", etlChangeScanService.lastMissing());
        body.put("stale", etlChangeScanService.lastStale());
        body.put("reindexed", reindexed);
        return R.ok(body);
    }

    /** CV-B5（op3）：三库对账（差集各封顶 200；存储异常 fail-soft 键内登记）。 */
    @org.springframework.web.bind.annotation.GetMapping("/consistency")
    public R<Map<String, Object>> consistency() {
        return R.ok(storageConsistencyService.consistency());
    }

    /** CY-C1b：开放时间规范化补算（内部令牌拦截面内；异步执行+任务中心记账）。 */
    @org.springframework.web.bind.annotation.PostMapping("/tasks/backfill/open-hours-norm")    public R<Map<String, Object>> backfillOpenHoursNorm(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "2000") Integer batchSize) {
        // CY 实弹 L8（2026-12-15）：t_etl_task.task_type 是 VARCHAR(16)（建表注释 SINGLE/BATCH/SCAN）——
        // 原字面量 BACKFILL_OPEN_HOURS_NORM 有 22 字符，插入任务行即“数据过长”，端点必然 500；按列宽改用短类型名
        com.travel.knowledge.entity.EtlTask task =
                etlTaskService.create(BACKFILL_OPEN_HOURS_NORM_TASK_TYPE, 1, null);
        final int size = batchSize == null ? 2000 : batchSize;
        new Thread(() -> {
            try {
                int updated = openHoursNormBackfillTask.backfill(size);
                etlTaskService.recordSuccess(task.getTaskId());
                log.info("[EtlController] open-hours-norm 补算完成: taskId={}, updated={}",
                        task.getTaskId(), updated);
            } catch (Exception failure) {
                etlTaskService.recordFailure(task.getTaskId(), String.valueOf(failure.getMessage()));
                log.warn("[EtlController] open-hours-norm 补算失败: taskId={}, err={}",
                        task.getTaskId(), failure.getMessage());
            }
        }, "open-hours-norm-backfill").start();
        return R.ok(Map.of("taskId", task.getTaskId()));
    }

    /**
     * CV-B4（op3）：管理编辑（内部写端点；internal-token 保护前缀内）。body=AttractionPatch
     * JSON；X-Operator-Id 头=操作者。BusinessException→R.fail(code,msg)；其余→50000。
     */
    @org.springframework.web.bind.annotation.PutMapping("/attractions/{id}")
    public R<Map<String, String>> updateAttraction(
            @org.springframework.web.bind.annotation.PathVariable Long id,
            @org.springframework.web.bind.annotation.RequestBody
            com.travel.knowledge.service.AttractionAdminService.AttractionPatch patch,
            @org.springframework.web.bind.annotation.RequestHeader(
                    value = "X-Operator-Id", required = false) Long operatorId) {
        try {
            String taskId = attractionAdminService.update(id, patch, operatorId);
            return R.ok(Map.of("taskId", taskId));
        } catch (BusinessException e) {
            return R.fail(e.getCode(), e.getMessage());
        } catch (Exception e) {
            log.warn("[EtlController] 管理编辑异常: id={}, err={}", id, String.valueOf(e));
            return R.fail(50000, "内部错误");
        }
    }

    /** CV-B4（op3）：重索引触发（不改数据；同上错误面）。 */
    @org.springframework.web.bind.annotation.PostMapping("/attractions/{id}/reindex")
    public R<Map<String, String>> reindexAttraction(
            @org.springframework.web.bind.annotation.PathVariable Long id,
            @org.springframework.web.bind.annotation.RequestHeader(
                    value = "X-Operator-Id", required = false) Long operatorId) {
        try {
            String taskId = attractionAdminService.reindex(id, operatorId);
            return R.ok(Map.of("taskId", taskId));
        } catch (BusinessException e) {
            return R.fail(e.getCode(), e.getMessage());
        } catch (Exception e) {
            log.warn("[EtlController] 重索引触发异常: id={}, err={}", id, String.valueOf(e));
            return R.fail(50000, "内部错误");
        }
    }

    /** CV-B3 / CW-D3：任务进度视图（端点出参形状；新增任务中心六面）。 */
    public record EtlTaskView(String taskId, String taskType, String status, Integer total,
                              Integer done, Integer failed, String error,
                              String errorCode, String userMessage, String stage,
                              String targetType, Long targetId,
                              java.time.LocalDateTime createdAt, java.time.LocalDateTime updatedAt,
                              java.time.LocalDateTime finishedAt) {
    }

    @PostMapping("/unindexed")
    public R<Integer> etlUnindexed() {
        log.info("触发增量 ETL");
        int count = etlService.etlUnindexed();
        // AP-A5a（GP-5）：增量导入成功→广播 city-counts 失效
        publishCityCountsInvalidation();
        // BB-2：ETL 写点→attraction 缓存失效（追加不替换，P0-⑷）
        attractionCache.evict("cities");
        // 城市坐标按需失效——四问复审修正：keys() 改 SCAN（与 BB-5 AdminCacheController 同口径，
        // 防 KEYS 阻塞 Redis 主线程；量级 <100 键微秒级，但统一模式防未来量级增长时踩坑）
        try (org.springframework.data.redis.core.Cursor<String> cursor = redisTemplate.scan(
                org.springframework.data.redis.core.ScanOptions.scanOptions()
                        .match(com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:coords:*").count(100).build())) {
            java.util.List<String> keys = new java.util.ArrayList<>();
            while (cursor.hasNext()) keys.add(cursor.next());
            if (!keys.isEmpty()) redisTemplate.delete(keys);
        } catch (Exception e) {
            // P0-⑴ fail-open：Redis 异常/scan 空 仅 WARN 跳过，ETL 主链路零阻断（与广播同口径）
            log.warn("coords 缓存 SCAN 失效跳过（fail-open）: {}", String.valueOf(e));
        }
        return R.ok(count);
    }

    /**
     * ETL 统计信息
     *
     * @return {total, indexed, unindexed}
     */
    @GetMapping("/stats")
    public R<Map<String, Object>> getStats() {
        return R.ok(etlService.getStats());
    }

    /**
     * AL-2a（GL-2）：城市语料计数——planning 侧 CityCorpusCache 数据源（只读观测面，
     * internal-token 保护前缀 /api/v1/etl/** 内）。行结构 {city, c} 转置为 Map 返回。
     */
    @GetMapping("/city-counts")
    public R<Map<String, Integer>> cityCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : attractionMapper.cityCounts()) {
            if (row.get("city") != null && row.get("c") instanceof Number n) {
                counts.put(row.get("city").toString(), n.intValue());
            }
        }
        return R.ok(counts);
    }

    /**
     * 从 JSON 文件导入景点数据
     *
     * @param filePath JSON 文件绝对路径
     * @return 成功导入数量
     
 M21-3（SEC-02-05）：导入目录白名单（fail-closed：未配置 base-dir 时拒绝一切导入）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.etl.import-base-dir:}")
    private String importBaseDir;

    @PostMapping("/import")
    public R<Integer> importFromJson(@RequestParam String filePath,
                                     @RequestParam(defaultValue = "insert") String mode,
                                     HttpServletResponse response) {
        requireImportPathAllowed(filePath);
        log.info("触发数据导入: baseDir 内文件");
        try {
            AttractionImportService.ImportResult result = importService.importWithStats(filePath, mode);
            // F119：入库事务提交后，并行 ETL（await 完成，契约不变）
            // BU-3b-iv：etlBatch 以 JOIN 视图运行——导入产物（实体）按 id 捞视图
            // CX-F2 op1：逐条 getById N+1 → 一次批量视图（空集短路在 service 内）
            java.util.List<Long> affectedIds = new java.util.ArrayList<>();
            for (com.travel.common.entity.attraction.Attraction a : result.affected()) {
                affectedIds.add(a.getId());
            }
            java.util.List<com.travel.knowledge.view.AttractionView> affectedViews =
                    attractionService.listViewsByIds(affectedIds);
            int etlOk = etlService.etlBatch(affectedViews);
            log.info("导入后并行 ETL: 处理 {} 条, 成功 {} 条", result.affected().size(), etlOk);
            // AP-A5a（GP-5）：导入成功（含并行 ETL）→广播 city-counts 失效；失败路径 catch 内不发布
            publishCityCountsInvalidation();
            // BB-2：ETL 写点→attraction 缓存失效（追加不替换，P0-⑷）
            attractionCache.evict("cities");
            // 城市坐标按需失效——四问复审修正：keys() 改 SCAN（与 BB-5 AdminCacheController 同口径，
            // 防 KEYS 阻塞 Redis 主线程；量级 <100 键微秒级，但统一模式防未来量级增长时踩坑）
            try (org.springframework.data.redis.core.Cursor<String> cursor = redisTemplate.scan(
                    org.springframework.data.redis.core.ScanOptions.scanOptions()
                            .match(com.agentic.framework.cache.core.RedisKeyRegistry.resolveNamespace(environment) + ":attr:coords:*").count(100).build())) {
                java.util.List<String> keys = new java.util.ArrayList<>();
                while (cursor.hasNext()) keys.add(cursor.next());
                if (!keys.isEmpty()) redisTemplate.delete(keys);
            } catch (Exception e) {
                // P0-⑴ fail-open：Redis 异常/scan 空 仅 WARN 跳过，ETL 主链路零阻断（与广播同口径）
                log.warn("coords 缓存 SCAN 失效跳过（fail-open）: {}", String.valueOf(e));
            }
            // F104 2.9：透传新增/更新/跳过统计（TC-13 的 R<Integer> 契约不变）
            response.setHeader("X-Import-Stats",
                    "{\"inserted\":" + result.stats().inserted()
                            + ",\"updated\":" + result.stats().updated()
                            + ",\"skipped\":" + result.stats().skipped()
                            + ",\"failed\":" + result.stats().failed() + "}");
            return R.ok(result.stats().inserted());
        } catch (Exception e) {
            // M21-3（SEC-05-06）：错误响应不再回显原始路径（防路径探测 oracle），详情仅入服务端日志
            log.error("数据导入失败: file={}", filePath, e);
            return R.fail(50003, "数据导入失败，详情见服务端日志");
        }
    }

    /**
     * AP-A5a（GP-5）：city-counts 缓存失效广播——planning 侧 CityCorpusCache 订阅即时失效
     * （AP-B2），替代既有 600s TTL 滞后。契约单源=方案 §〇（P0㉖ 逐字冻结，禁自创字段）。
     * fail-open：广播尽力而为——Redis 不可达仅 WARN，导入主链路零阻断（退化为既有 TTL 行为）。
     */
    private void publishCityCountsInvalidation() {
        try {
            String channel = CacheInvalidationContract.channelFor(
                    RedisKeyRegistry.resolveNamespace(environment));
            redisTemplate.convertAndSend(channel,
                    com.travel.common.constant.CacheInvalidationContracts.PAYLOAD_CITY_COUNTS);
            log.info("已发布 city-counts 失效广播: channel={}", channel);
        } catch (Exception e) {
            log.warn("city-counts 失效广播发布失败（fail-open，缓存按 TTL 过期）: {}", String.valueOf(e));
        }
    }

    /**
     * M21-3（SEC-02-05 止血）：filePath 必须位于配置的导入根目录内
     * （toRealPath 前缀断言，阻断 ../穿越与任意路径读/知识库投毒入口）。
     */
    private void requireImportPathAllowed(String filePath) {
        if (importBaseDir == null || importBaseDir.isBlank()) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ETL_IMPORT_DIR_NOT_CONFIGURED);
        }
        try {
            java.nio.file.Path base = java.nio.file.Paths.get(importBaseDir).toRealPath();
            java.nio.file.Path requested = java.nio.file.Paths.get(filePath).toAbsolutePath().normalize();
            // M22-3（Reviewer #5）：requested 亦归一化真实路径（阻断符号链接前缀伪造）；
            // 不存在的文件随后续读取自然报错，此处仅在可解析时做前缀断言
            if (java.nio.file.Files.exists(requested)) {
                requested = requested.toRealPath();
            }
            if (!requested.startsWith(base)) {
                throw new com.travel.common.exception.BusinessException(ErrorCode.ETL_FILE_OUT_OF_BASE);
            }
        } catch (java.io.IOException e) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.ETL_DIR_UNAVAILABLE);
        }
    }

    /** CW-B5（#43）+CY-D1 op3：导入链就绪探针（内部令牌保护；不回显路径）。
     *  configured=白名单已配置；dirAvailable=目录可解析；CY-D1 candidateDir=爬虫侧自查入参
     *  （非空时按 requireImportPathAllowed 同款 base/候选归一前缀断言计算 inBase，不回显路径）。 */
    @org.springframework.web.bind.annotation.GetMapping("/import/readiness")
    public com.travel.common.result.R<java.util.Map<String, Object>> importReadiness(
            @org.springframework.web.bind.annotation.RequestParam(required = false) String candidateDir) {
        boolean configured = importBaseDir != null && !importBaseDir.isBlank();
        boolean available = false;
        if (configured) {
            try {
                available = java.nio.file.Files.isDirectory(java.nio.file.Paths.get(importBaseDir).toRealPath());
            } catch (java.io.IOException ignored) {
                available = false;
            }
        }
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("configured", configured);
        body.put("dirAvailable", available);
        if (candidateDir != null && !candidateDir.isBlank()) {
            boolean inBase = false;
            if (configured) {
                try {
                    java.nio.file.Path base = java.nio.file.Paths.get(importBaseDir).toRealPath().normalize();
                    java.nio.file.Path cand = java.nio.file.Paths.get(candidateDir).toRealPath().normalize();
                    inBase = cand.startsWith(base);
                } catch (java.io.IOException ignored) {
                    inBase = false;
                }
            }
            body.put("inBase", inBase);
        }
        return com.travel.common.result.R.ok(body);
    }
}
