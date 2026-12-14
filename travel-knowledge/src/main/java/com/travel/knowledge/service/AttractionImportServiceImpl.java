package com.travel.knowledge.service;

import com.travel.common.entity.attraction.Attraction;
import com.travel.common.data.SourceConfidence;
import com.travel.common.util.JsonUtils;
import com.travel.knowledge.etl.AttractionEtlService;
import com.travel.knowledge.etl.AttractionFieldNormalizer;
import com.travel.knowledge.etl.EtlOutboxService;
import com.travel.knowledge.etl.FieldMergePolicy;
import com.travel.knowledge.repository.AttractionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 景点数据导入服务
 *
 * <p>从 JSON 文件导入景点数据到 MySQL，并触发 ETL 写入 Milvus + ES。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttractionImportServiceImpl implements AttractionImportService {

    private final AttractionMapper attractionMapper;
    private final com.travel.knowledge.repository.AttractionMetricMapper metricMapper;
    private final MetricAssembler metricAssembler;
    private final AttractionEtlService etlService;
    /** DG-3b：变更事件 outbox 写入（兜底一致性通道；与导入同事务） */
    private final EtlOutboxService etlOutboxService;

    /** CX-F2 op2：分批事务模板（Boot 自动装配；每批独立提交） */
    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    /** CX-F2 op2：回退键——true=旧整文件单事务行为（默认 false=分批事务） */
    @org.springframework.beans.factory.annotation.Value("${travel.etl.import.single-transaction:false}")
    private boolean importSingleTransaction;

    /** 单测直赋（E-4 包私有 setter 判例） */
    void setImportSingleTransaction(boolean v) {
        this.importSingleTransaction = v;
    }

    /**
     * 从 JSON 文件导入景点
     *
     * 从 JSON 文件导入景点并返回统计（F104 2.9：insert/upsert）。
     * CV-I1⑧：importFromJsonFile ×2 薄包装零调用面退役（importWithStats 为唯一活面）。
     *
     * @return {inserted, updated, skipped}
     */
    // CX-F2 op2：方法级 @Transactional 退役——默认分批事务（每 200 行一提交，
    // 批内失败整批回滚记 failed 不再中断文件；语义变化=整文件原子 → 分批原子，
    // 已提交批不回滚）。回退键 travel.etl.import.single-transaction=true 保留旧路径。
    public ImportResult importWithStats(String filePath, String mode) throws Exception {
        // F30：统一路径分隔符（Windows 反斜杠 → 正斜杠），
        // 避免 Postman 传入原始反斜杠或 URL 编码差异导致 File 定位失败；跨平台均安全。
        String normalizedPath = filePath == null ? null : filePath.replace('\\', '/');
        log.info("开始导入景点数据: {}", normalizedPath);
        File file = new File(normalizedPath);
        if (!file.exists()) {
            throw new IllegalArgumentException("文件不存在: " + normalizedPath);
        }

        // M8-1 附带加固：显式 try-with-resources 关闭输入流，避免任何平台上
        // 文件句柄延迟释放（Windows 文件锁/扫描器场景下影响临时目录清理）。
        // CG-C1（R2-1 三步①）：readValue(List<Attraction>) 改 Map 中间形态——Raw 层
        // openHours/rating 指标承接列不再被 13 列绑定静默丢弃
        List<Map<String, Object>> rawMaps;
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(file.toPath())) {
            rawMaps = JsonUtils.getMapper().readValue(in,
                    JsonUtils.getMapper().getTypeFactory().constructCollectionType(List.class, Map.class));
        }
        // CG-C1（R2-1 三步②）：双构造——Map→Attraction（13 列绑定照旧）+ Map→指标种子提取
        List<Attraction> attractions = new ArrayList<>();
        List<MetricSeed> metricSeeds = new ArrayList<>();
        for (Map<String, Object> rawItem : rawMaps) {
            attractions.add(JsonUtils.getMapper().convertValue(rawItem, Attraction.class));
            // CH-B4: metric seed passes the external-text single entry point checkExternalText
            // (sanitize + high-risk determination): clean value stores the sanitized form; high-risk seed -> null
            // fail-closed (BT-7a same semantics, metric table does not absorb the injection surface)
            String seedOpenHours = com.travel.knowledge.rag.support.WebEnrichExtractor
                    .checkExternalText(extractMetricOpenHours(rawItem));
            metricSeeds.add(new MetricSeed(seedOpenHours, extractMetricRating(rawItem)));
        }

        int success = 0;
        int updated = 0;
        int skip = 0;
        int failed = 0;
        List<String> failureNotes = new ArrayList<>();
        List<Attraction> affected = new ArrayList<>();
        // BW-4c①：存在性查询每批一次+内存匹配（原逐条两次 selectOne）
        Map<String, Attraction> existingByPoi = new java.util.LinkedHashMap<>();
        Map<String, Attraction> existingByNameCity = new java.util.LinkedHashMap<>();
        prefetchExisting(attractions, existingByPoi, existingByNameCity);
        // CX-F2 op2：分批驱动（默认 200 行一事务，批内失败整批回滚记 failed 不中断文件；
        // 回退键 travel.etl.import.single-transaction=true=旧整文件单事务+条目级隔离）
        final int CHUNK = 200;
        Counters acc = new Counters();
        if (importSingleTransaction) {
            org.springframework.transaction.support.TransactionTemplate oneShot =
                    new org.springframework.transaction.support.TransactionTemplate(
                            transactionTemplate.getTransactionManager());
            oneShot.executeWithoutResult(tx -> processRange(attractions, metricSeeds, 0, attractions.size(),
                    mode, existingByPoi, existingByNameCity, affected, failureNotes, acc, true));
        } else {
            for (int from = 0; from < attractions.size(); from += CHUNK) {
                int end = Math.min(from + CHUNK, attractions.size());
                List<Attraction> batchAffected = new ArrayList<>();
                List<String> batchNotes = new ArrayList<>();
                Counters batchAcc = new Counters();
                final int f = from;
                final int e2 = end;
                try {
                    transactionTemplate.executeWithoutResult(tx -> processRange(
                            attractions, metricSeeds, f, e2, mode,
                            existingByPoi, existingByNameCity, batchAffected, batchNotes, batchAcc, false));
                    // 仅成功批合并（回滚批的内存聚合不进总账）
                    affected.addAll(batchAffected);
                    failureNotes.addAll(batchNotes);
                    acc.add(batchAcc);
                } catch (Exception batchEx) {
                    failed += end - from;
                    // CY 实弹 L9（2026-12-15）：只打印 getMessage() 时，消息为空的异常会留下一行“err=”——实弹里爬虫导入
                    // 整批回滚 25/25 却查不到原因。补异常类名并带栈；失败清单同步带上类名（对外仍只有原因，不含条目原文）。
                    String reason = batchEx.getClass().getName()
                            + (batchEx.getMessage() == null ? "" : ": " + batchEx.getMessage());
                    failureNotes.add("batch[" + from + "," + end + ") rolled back: " + reason);
                    log.error("[AttractionImport] 批内失败整批回滚（CX-F2 op2）: range=[{},{}), err={}",
                            from, end, reason, batchEx);
                }
            }
        }
        success = acc.success;
        updated = acc.updated;
        skip = acc.skip;
        failed += acc.failed;

        log.info("导入完成(mode={}): 总计={}, 新增={}, 更新={}, 跳过={}, 失败={}",
                mode, attractions.size(), success, updated, skip, failed);
        if (!failureNotes.isEmpty()) {
            log.warn("[Import] 条目失败清单: {}", failureNotes);
        }
        return new ImportResult(new ImportStats(success, updated, skip, failed), affected);
    }

    /** CX-F2 op2：区间内逐条处理（原主循环体逐字迁入；isolatePerItem=true=条目级
     *  失败 catch 记 failed（旧单事务语义），false=异常上抛触发整批回滚（分批语义）） */
    private void processRange(List<Attraction> attractions, List<MetricSeed> metricSeeds,
                              int from, int end, String mode,
                              Map<String, Attraction> existingByPoi, Map<String, Attraction> existingByNameCity,
                              List<Attraction> affected, List<String> failureNotes, Counters acc,
                              boolean isolatePerItem) {
        for (int i = from; i < end; i++) {
            Attraction a = attractions.get(i);
            MetricSeed metricSeed = metricSeeds.get(i);
            try {
                // CE-D2（R2-2 单咽喉点消毒）：manual/crawler/全部队列来源唯一汇入点——外部文本
                // 字段经 WebEnrichExtractor 同源消毒（public 单入口不复制词表）；高危命中=该条
                // 拒入（fail-closed，BT-7a 同语义），清洗面剥离 script/iframe/style+控制符。
                String cleanDescription = com.travel.knowledge.rag.support.WebEnrichExtractor.checkExternalText(a.getDescription());
                String cleanAddress = com.travel.knowledge.rag.support.WebEnrichExtractor.checkExternalText(a.getAddress());
                // 哨兵判定：仅"非空输入→null（高危命中）"计拒入；null 输入=无表面原样透传
                // CY-D2 op1：复制粘贴错误修正——地址哨兵应比对自己的 cleanAddress（原比对
                // cleanDescription 致高危地址不被拒且旧值被置空）
                boolean rejected = (a.getDescription() != null && cleanDescription == null)
                        || (a.getAddress() != null && cleanAddress == null);
                if (rejected) {
                    acc.skip++;
                    failureNotes.add("high-risk external text rejected: " + a.getName());
                    log.warn("[AttractionImport] 高危外部文本拒入（fail-closed）: name={}, city={}",
                            a.getName(), a.getCity());
                    continue;
                }
                a.setDescription(cleanDescription);
                a.setAddress(cleanAddress);
                // 检查是否已存在（按名称+城市去重；内存匹配）
                Attraction existing = matchExisting(a, existingByPoi, existingByNameCity);
                if (existing != null) {
                    if (!"upsert".equalsIgnoreCase(mode)) {
                        acc.skip++;
                        continue;
                    }
                    // F110-B：字段级合并策略（非空 且 来源置信度不低于现有值才覆盖），
                    // 取代 F108 的空值保护特例；身份字段 name/city/poiId 不覆盖。
                    mergeFields(existing, a,
                            SourceConfidence.ofSource(existing.getSource()),
                            SourceConfidence.ofSource(a.getSource()));
                    // BU-3b-iii/iv：指标侧=既有指标行 indexed 重置（@Transactional 同库本地事务）
                    attractionMapper.updateById(existing);
                    upsertMetricRow(existing.getId(), metricSeed.openHours(), metricSeed.rating());
                    // DG-3b：同事务写 outbox 变更事件（兜底一致性通道；XADD 接线随 DG-3c/审计裁决）
                    etlOutboxService.writeEvent(existing.getId(), "UPDATE");
                    affected.add(existing);
                    acc.updated++;
                    continue;
                }

                // BU-3b-iv：source 默认值留主表；指标初值入指标表
                if (a.getSource() == null) a.setSource("manual");

                attractionMapper.insert(a);
                // 方案 BU-3c 口径：爬虫导入=原始数据入主表+指标初值默认入指标表（同库本地事务）
                upsertMetricRow(a.getId(), metricSeed.openHours(), metricSeed.rating());
                // DG-3b：同事务写 outbox 变更事件（新增行同样进入兜底一致性通道）
                etlOutboxService.writeEvent(a.getId(), "INSERT");
                affected.add(a);
                acc.success++;
            } catch (Exception e) {
                if (!isolatePerItem) {
                    throw e; // CX-F2 op2：分批语义=整批回滚
                }
                acc.failed++;
                // BW-4c②：条目级失败聚合（id/身份键+原因），入日志与 failed 计数
                failureNotes.add((a.getPoiId() != null ? "poi:" + a.getPoiId() : a.getName() + "/" + a.getCity())
                        + "=" + e.getMessage());
                log.error("导入失败: name={}, city={}, error={}",
                        a.getName(), a.getCity(), e.getMessage());
            }
        }
    }

    /** CG-C1（R2-1 三步②）：指标种子（CX-F2 提升为类级——processRange 引用面） */
    private record MetricSeed(String openHours, java.math.BigDecimal rating) {
    }

    /** CX-F2 op2：分批事务计数器（批内聚合，成功批并账） */
    private static final class Counters {
        int success;
        int updated;
        int skip;
        int failed;

        void add(Counters o) {
            this.success += o.success;
            this.updated += o.updated;
            this.skip += o.skip;
            this.failed += o.failed;
        }
    }

    /** RG-1: name+city composite-key separator U+0000 (collision-proof; never occurs in names).
     * Literal NUL bytes in source made the file un-greppable/un-editable and caused an
     * invisible splice mismatch (E-168#9 follow-up) - now explicit unicode escape. */
    private static final String NAME_CITY_SEP = "\u0000";

    /** BW-4c①：批量预载存在性行（poiId 集与 name+city 对各一次 IN 查询，替代逐条 selectOne）。 */
    private void prefetchExisting(List<Attraction> attractions,
                                  Map<String, Attraction> byPoi,
                                  Map<String, Attraction> byNameCity) {
        List<String> poiIds = attractions.stream()
                .map(Attraction::getPoiId)
                .filter(p -> p != null && !p.isBlank())
                .distinct()
                .toList();
        if (!poiIds.isEmpty()) {
            for (Attraction row : attractionMapper.selectByPoiIds(poiIds)) {
                byPoi.put(row.getPoiId(), row);
            }
        }
        // RG-1(E-168#9): List<String[]> + XML #{p[0]} index binding -> runtime BindingException;
        // switch to entity pairs (name+city non-null, deduped), XML named-property binding, semantics unchanged.
        Map<String, Attraction> distinctPairs = new java.util.LinkedHashMap<>();
        for (Attraction a : attractions) {
            if (a.getName() != null && a.getCity() != null) {
                distinctPairs.putIfAbsent(a.getName() + NAME_CITY_SEP + a.getCity(), a);
            }
        }
        if (!distinctPairs.isEmpty()) {
            for (Attraction row : attractionMapper.selectByNameCityPairs(List.copyOf(distinctPairs.values()))) {
                byNameCity.put(row.getName() + NAME_CITY_SEP + row.getCity(), row);
            }
        }
    }

    /** BW-4c①：内存匹配（优先 poi_id 幂等键，其次 name+city），语义与原 findExisting 逐条查询一致。 */
    private Attraction matchExisting(Attraction a,
                                     Map<String, Attraction> byPoi,
                                     Map<String, Attraction> byNameCity) {
        if (a.getPoiId() != null && !a.getPoiId().isBlank()) {
            Attraction hit = byPoi.get(a.getPoiId());
            if (hit != null) {
                return hit;
            }
        }
        if (a.getName() == null || a.getCity() == null) {
            return null;
        }
        return byNameCity.get(a.getName() + NAME_CITY_SEP + a.getCity());
    }

    /** F110-B 字段级合并：DG-2 起统一委托 {@link FieldMergePolicy}（口径单点；身份字段永不覆盖） */
    private void mergeFields(Attraction t, Attraction incoming,
                             SourceConfidence tConf, SourceConfidence inConf) {
        t.setDistrict(FieldMergePolicy.choose(t.getDistrict(), tConf, incoming.getDistrict(), inConf));
        t.setType(FieldMergePolicy.choose(t.getType(), tConf, incoming.getType(), inConf));
        t.setDescription(FieldMergePolicy.choose(t.getDescription(), tConf, incoming.getDescription(), inConf));
        t.setLat(FieldMergePolicy.choose(t.getLat(), tConf, incoming.getLat(), inConf));
        t.setLng(FieldMergePolicy.choose(t.getLng(), tConf, incoming.getLng(), inConf));
        t.setAddress(FieldMergePolicy.choose(t.getAddress(), tConf, incoming.getAddress(), inConf));
        t.setTags(FieldMergePolicy.choose(t.getTags(), tConf, incoming.getTags(), inConf));
        t.setImageUrl(FieldMergePolicy.choose(t.getImageUrl(), tConf, incoming.getImageUrl(), inConf));
        t.setSource(FieldMergePolicy.choose(t.getSource(), tConf, incoming.getSource(), inConf));
        // DG-2：身份字段（poiId）经策略单点——永不覆盖，仅旧值空时回填
        t.setPoiId(FieldMergePolicy.chooseIdentity(t.getPoiId(), incoming.getPoiId()));
        // BU-3b-iv：指标字段（openHours 族）已分表——导入面指标值=默认初值（方案 BU-3c），
        // 指标数据经 enrichment/writeback 通道产生
    }

    /** CY 实弹 L9（2026-12-15）：t_attraction_metric.open_hours 的列宽（VARCHAR(100)）。 */
    static final int OPEN_HOURS_RAW_MAX_LEN = 100;

    /**
     * BV-3：指标行原子 upsert——新行插入初值；既有行仅重置 indexed=0。
     * 单条 SQL 同时覆盖新增/更新分支，调用方事务包裹。
     */
    private void upsertMetricRow(Long attractionId, String openHours, java.math.BigDecimal rating) {
        // CY-C1b：入库时同步产出规范化营业时间（不可识别=null）——按完整原文计算
        String openHoursNorm = com.travel.knowledge.etl.AttractionFieldNormalizer.normalizeOpenHoursRecognized(openHours);
        metricMapper.upsertInitialMetric(attractionId, clipOpenHoursRaw(openHours), openHoursNorm, rating);
    }

    /**
     * CY 实弹 L9（2026-12-15）：营业时间原文承接列按列宽截断。高德营业时间原文是季节性作息长文（实弹见到 185 字），
     * 超宽值在 upsertInitialMetric 触发“数据过长”，而分批事务语义=一条失败整批回滚——实弹里爬虫一页 25 条全部导入失败。
     */
    static String clipOpenHoursRaw(String openHours) {
        if (openHours == null || openHours.length() <= OPEN_HOURS_RAW_MAX_LEN) {
            return openHours;
        }
        return openHours.substring(0, OPEN_HOURS_RAW_MAX_LEN);
    }

    /** CG-C1（R2-1 三步②）：Raw Map 提取 openHours——opentime_week 优先/opentime_today
     * 兜底/openHours 字段兜底（CF-B2 Raw 层字段映射契约）；空/缺失=null。包内可见=单测直测面。 */
    static String extractMetricOpenHours(Map<String, Object> raw) {
        for (String key : new String[]{"opentime_week", "opentime_today", "openHours"}) {
            Object v = raw.get(key);
            // CH-B4: scalar guard - when non-scalar shapes like Map/List sneak in (poisoned Raw), String.valueOf
            // would produce a "{...}" garbage string stored directly; null is returned here (fail-closed)
            if (v instanceof String s && !s.isBlank()) {
                // CH-B3: seed passes GuardTextNormalizer before storage (zero-width strip +
                // NFKC fold, fullwidth clock "09:00" aligns with OpenHoursParser).
                return com.agentic.framework.core.content.GuardTextNormalizer
                        .normalize(String.valueOf(v));
            }
        }
        return null;
    }

    /** CG-C1（R2-1 三步②）：Raw Map 提取 rating——字符串容错 parse（空/非数值=null）。包内可见=单测直测面。 */
    static java.math.BigDecimal extractMetricRating(Map<String, Object> raw) {
        Object v = raw.get("rating");
        if (v == null) {
            return null;
        }
        try {
            return new java.math.BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

}
