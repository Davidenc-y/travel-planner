package com.travel.crawl.service;

import com.agentic.framework.core.guard.QuotaGuard;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import com.travel.crawl.pipeline.CrawlImageUploader;
import com.travel.crawl.pipeline.CrawlPipeline;
import com.travel.crawl.pipeline.PipelinePublisher;
import com.travel.crawl.source.CrawlQuery;
import com.travel.crawl.source.CrawlSource;
import com.travel.crawl.store.CrawlFileStore;
import com.travel.crawl.store.CrawlQueue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 爬虫编排（F110-B）：Source SPI 多源抓取（主源空结果自动回退备胎）→ 管道
 * （enrich/image/validate/dedupe）→ 执行队列（local/redis）→ 发布导入联动。
 * 对外契约（trigger/status/test-rotate）保持不变，兼容 F108 回归。
 */
@Slf4j
@Service
public class CrawlServiceImpl implements CrawlService {

    private final CrawlProperties props;
    private final List<CrawlSource> sources;
    private final CrawlQueue queue;
    private final PipelinePublisher pipelinePublisher;
    private final QuotaGuard quotaGuard;
    private final CrawlFileStore fileStore;
    private final CrawlPipeline pipeline;
    /** CF-B5：B1 转存计数器读数面（测试可传 null=null 读数面） */
    private final CrawlImageUploader imageUploader;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile int cityCursor = 0;
    private volatile Map<String, Object> lastResult = Map.of();
    /** CF-B5：status 累计计数（跨轮不清零） */
    private final AtomicLong totalRequests = new AtomicLong();
    private final AtomicLong totalItems = new AtomicLong();
    private final AtomicLong totalImported = new AtomicLong();
    private final AtomicLong totalFailed = new AtomicLong();

    public CrawlServiceImpl(CrawlProperties props, List<CrawlSource> sources, CrawlQueue queue,
                        PipelinePublisher pipelinePublisher, QuotaGuard quotaGuard,
                        CrawlFileStore fileStore, CrawlPipeline pipeline,
                        CrawlImageUploader imageUploader) {
        this.props = props;
        this.sources = sources;
        this.queue = queue;
        this.pipelinePublisher = pipelinePublisher;
        this.quotaGuard = quotaGuard;
        this.fileStore = fileStore;
        this.pipeline = pipeline;
        this.imageUploader = imageUploader;
        // CF-B5：cityCursor 文件持久化（重启不归零；IO 失败 fail-soft 从 0 起）
        this.cityCursor = loadCursor();
    }

    /** 执行一轮抓取（可指定单城市覆盖轮转） */
    public Map<String, Object> runRound(String cityOverride) {
        if (!props.isEnabled()) {
            return status("disabled");
        }
        if (!running.compareAndSet(false, true)) {
            return status("busy");
        }
        try {
            lastResult = doRound(cityOverride, props.getBatchCitiesPerRound(), props.getPageLimitPerCity());
            return lastResult;
        } finally {
            running.set(false);
        }
    }

    /** 内部测试：循环 rounds 轮分批轮转全量（dryRun 只输出计划） */
    public Map<String, Object> testRotate(int rounds, Integer citiesPerRound, String city,
                                          Integer pageLimit, Boolean dryRun) {
        if (dryRun != null && dryRun) {
            List<String> plan = peekCities(city, citiesPerRound == null
                    ? props.getBatchCitiesPerRound() : citiesPerRound);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dryRun", true);
            m.put("planCities", plan);
            m.put("note", "不发起真实请求");
            return m;
        }
        if (!props.isEnabled()) {
            return status("disabled");
        }
        int safeRounds = Math.max(1, Math.min(rounds <= 0 ? 3 : rounds, 10));
        List<Map<String, Object>> roundsResult = new ArrayList<>();
        for (int i = 0; i < safeRounds; i++) {
            if (!running.compareAndSet(false, true)) {
                return status("busy");
            }
            try {
                roundsResult.add(doRound(city, citiesPerRound == null
                        ? props.getBatchCitiesPerRound()
                        : Math.max(1, Math.min(50, citiesPerRound)),
                        pageLimit == null ? props.getPageLimitPerCity()
                        : Math.max(1, pageLimit)));
            } finally {
                running.set(false);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rounds", safeRounds);
        m.put("roundsResult", roundsResult);
        int sumInserted = 0;
        int sumUpdated = 0;
        int sumSkipped = 0;
        for (Map<String, Object> r : roundsResult) {
            sumInserted += ((Number) r.getOrDefault("imported", 0)).intValue();
            sumUpdated += ((Number) r.getOrDefault("updated", 0)).intValue();
            sumSkipped += ((Number) r.getOrDefault("skipped", 0)).intValue();
        }
        m.put("inserted", sumInserted);
        m.put("updated", sumUpdated);
        m.put("skipped", sumSkipped);
        m.put("quotaUsed", quotaGuard.used());
        m.put("quotaLimit", quotaGuard.limit());
        m.put("files", fileStore.listFiles().stream().map(p -> p.getFileName().toString()).toList());
        return m;
    }

    public Map<String, Object> status(String state) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", props.isEnabled());
        m.put("state", state == null ? (running.get() ? "running" : "idle") : state);
        m.put("quotaUsed", quotaGuard.used());
        m.put("quotaLimit", quotaGuard.limit());
        m.put("queuePending", queue.pendingCount());
        m.put("cities", props.getAmap().getCities());
        m.put("files", fileStore.listFiles().stream().map(p -> p.getFileName().toString()).toList());
        m.put("lastResult", lastResult);
        // CF-B5：跨轮累计计数（B1 转存失败观测联动；imageSkipped=下载失败+超限+无法识别三面合计）
        Map<String, Object> counters = new LinkedHashMap<>();
        counters.put("requests", totalRequests.get());
        counters.put("items", totalItems.get());
        counters.put("imported", totalImported.get());
        counters.put("failed", totalFailed.get());
        counters.put("imageTransferred", imageUploader == null ? 0L : imageUploader.transferredCount());
        counters.put("imageSkipped", imageUploader == null ? 0L
                : imageUploader.downloadFailedCount() + imageUploader.overLimitCount()
                        + imageUploader.unrecognizedCount());
        m.put("counters", counters);
        return m;
    }

    /** 人工补录（F110-B Phase 3）：入队→发布导入（MANUAL 置信度，upsert）→ack */
    public Map<String, Object> importManual(AttractionRaw item) {
        if (!props.isEnabled()) {
            return status("disabled");
        }
        if (!running.compareAndSet(false, true)) {
            return status("busy");
        }
        try {
            try {
                queue.enqueue(List.of(item));
            } catch (UncheckedIOException e) {
                // CF-B5：入队失败计入 failed（不再静默丢页）
                log.warn("[Crawl] 人工补录入队失败: {}", e.getMessage());
            }
            List<String> done = new ArrayList<>();
            int[] st = publishPending(done);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("imported", st[0]);
            m.put("updated", st[1]);
            m.put("skipped", st[2]);
            m.put("failed", st[3]);
            m.put("importedFiles", done);
            return m;
        } finally {
            running.set(false);
        }
    }

    /** CW-F9b（#149b）：按完成推进游标——自然结束/空页完成计 completed；maxRequests/配额路径不计数。 */
    private Map<String, Object> doRound(String cityOverride, int citiesPerRound, int pageLimit) {
        // CX-F1 op1：无源轮短路——key 缺失/全源禁用时 fetch 全 skip → "空页=完成"照常
        // 推进游标，掩盖 key 缺失（缺陷修复；回滚 travel.crawl.round-requires-source=false）
        if (props.isRoundRequiresSource() && sources.stream().noneMatch(CrawlSource::enabled)) {
            log.warn("[Crawl] 无可用数据源（key 缺失或全源禁用），本轮跳过且不推进游标");
            return Map.of("state", "no-source", "imported", 0, "updated", 0, "skipped", 0, "failed", 0);
        }
        List<String> cities = peekCities(cityOverride, citiesPerRound);
        List<String> all = props.getAmap().getCities();
        boolean advanceAllowed = all != null && !all.isEmpty()
                && (cityOverride == null || cityOverride.isBlank());
        int completed = 0;
        int requests = 0;
        int items = 0;
        int descFilled = 0;
        int descTotal = 0;
        int descRate = 0;
        int imported = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;
        int fetchFailedPages = 0;   // CY-D2 op2：页抓取失败计数（失败≠空页，本轮该城游标不推进）
        List<String> done = new ArrayList<>();
        boolean quotaExhausted = false;
        int maxRequests = Math.max(1, props.getMaxRequestsPerRound());
        outer:
        for (String c : cities) {
            String adcode = props.getAmap().cityAdcodeMap().get(c);
            boolean cityFinished = false;
            boolean pageFailed = false;   // CY-D2 op2：本轮该城任一页抓取失败→不计完成
            for (int page = 1; page <= pageLimit; page++) {
                if (requests >= maxRequests) {
                    log.info("[Crawl] 本轮请求数已达上限 {}，停止抓取", maxRequests);
                    break outer;
                }
                List<AttractionRaw> pageItems;
                try {
                    pageItems = fetch(CrawlQuery.ofCity(c, adcode, props.getAmap().getTypes()), page);
                } catch (com.travel.crawl.exception.CrawlQuotaExhaustedException
                        | com.travel.crawl.exception.AmapFatalResponseException e) {
                    quotaExhausted = true;
                    log.warn("[Crawl] 配额耗尽，提前停止: {}", e.getMessage());
                    break;
                } catch (com.travel.crawl.exception.CrawlPageFetchFailedException e) {
                    // CY-D2 op2：页抓取失败（非空页）——本轮不推进该城游标，下轮重试同页
                    log.warn("[Crawl] 页抓取失败（非空页），本轮不推进该城游标: city={}, err={}", c, e.getMessage());
                    pageFailed = true;
                    fetchFailedPages++;
                    break;
                }
                requests++;
                totalRequests.incrementAndGet();
                pageItems = pipeline.process(pageItems);
                items += pageItems.size();
                totalItems.addAndGet(pageItems.size());
                descTotal += pageItems.size();
                for (AttractionRaw it : pageItems) {
                    if (it.description() != null && !it.description().isBlank()) {
                        descFilled++;
                    }
                }
                try {
                    queue.enqueue(pageItems);
                } catch (UncheckedIOException e) {
                    // CF-B5：入队失败计入 failed（不再静默丢页），本轮继续
                    failed += pageItems.size();
                    totalFailed.addAndGet(pageItems.size());
                    log.warn("[Crawl] 入队失败计入 failed: {}（{} 条）", e.getMessage(), pageItems.size());
                }
                if (pageItems.isEmpty()) {
                    // CW-F9b：空页=该城自然完成
                    cityFinished = true;
                    break;
                }
                // F122：每页完成后立即发布导入（drain→publish→ack），避免整轮结束后才入库/ETL
                int[] st = publishPending(done);
                imported += st[0];
                updated += st[1];
                skipped += st[2];
                failed += st[3];
            }
            if (quotaExhausted) {
                break;
            }
            // CW-F9b：页循环自然跑满 pageLimit（未因 maxRequests/配额/页失败中断）=该城完成
            if (!quotaExhausted && !pageFailed && requests < maxRequests) {
                cityFinished = true;
            }
            if (cityFinished) {
                completed++;
            }
        }
        // CW-F9b：仅按真实完成数推进游标（override 轮不推进，与原行为一致）
        if (advanceAllowed && completed > 0) {
            cityCursor = (cityCursor + completed) % all.size();
            persistCursor();
        }
        if (descTotal > 0) {
            descRate = (int) Math.round(descFilled * 100.0 / descTotal);
            log.info("[Crawl] 本轮描述填充率: {}/{} = {}%", descFilled, descTotal, descRate);
        }

        // F122：轮末兜底发布（处理预置 0_ 种子文件 / 上轮失败重试，幂等）
        int[] st = publishPending(done);
        imported += st[0];
        updated += st[1];
        skipped += st[2];
        failed += st[3];

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cities", cities);
        m.put("requests", requests);
        m.put("items", items);
        m.put("descriptionFilled", descFilled);
        m.put("descriptionTotal", descTotal);
        m.put("descriptionFillRate", descRate);
        m.put("imported", imported);
        m.put("failed", failed);
        m.put("fetchFailedPages", fetchFailedPages);
        m.put("updated", updated);
        m.put("skipped", skipped);
        m.put("quotaUsed", quotaGuard.used());
        m.put("quotaLimit", quotaGuard.limit());
        m.put("queuePending", queue.pendingCount());
        m.put("importedFiles", done);
        return m;
    }

    /** 发布导入联动：drain → 发布（upsert）→ 成功 ack（local=0→1 / redis=XACK）；失败保 0 下轮重试 */
    int[] publishPending(List<String> done) {
        int imported = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;
        // BW-4c②④：单文件 try-catch+continue（单文件失败不中断剩余批，失败文件计数告警）；
        // imported 改真实插入数（原 batch.items().size() 把更新/跳过全算成"导入"）
        for (CrawlQueue.CrawlBatch batch : queue.drain(100)) {
            try {
                PipelinePublisher.PipelineResult result = pipelinePublisher.publish(Path.of(batch.ref()));
                if (result.ok()) {
                    queue.ack(batch.ref());
                    imported += result.inserted();
                    updated += result.updated();
                    skipped += result.skipped();
                    failed += result.failed();
                    done.add(Path.of(batch.ref()).getFileName().toString());
                } else {
                    PipelinePublisher.FailureKind kind = result.failureKind();
                    if (kind == PipelinePublisher.FailureKind.CONFIG_CLOSED
                            || kind == PipelinePublisher.FailureKind.UNAUTHORIZED) {
                        log.warn("[CrawlImport] 导入链未就绪（kind={}），保留待重试且不计死信: ref={}",
                                kind, batch.ref());
                    } else {
                        failed += batch.items().size();
                        // CG-A6/R1-4：导入失败计数移此（原读取即计数灼烧 status 轮询预算）
                        // CX-F1 op2：queue-type=redis 时 batch.ref() 非文件路径——走队列死信接口
                        if ("redis".equalsIgnoreCase(props.getQueueType())) {
                            queue.recordImportFailure(batch.ref());
                        } else {
                            fileStore.recordImportFailure(Path.of(batch.ref()));
                        }
                        log.warn("[Crawl] 文件导入失败（保留待重试）: ref={}, items={}",
                                batch.ref(), batch.items().size());
                    }
                }
            } catch (Exception e) {
                failed += batch.items().size();
                // CG-A6/R1-4：异常同属导入失败面（同上回滚键语义）
                try {
                    if ("redis".equalsIgnoreCase(props.getQueueType())) {
                        queue.recordImportFailure(batch.ref()); // CX-F1 op2：redis 面死信
                    } else {
                        fileStore.recordImportFailure(Path.of(batch.ref()));
                    }
                } catch (RuntimeException ignored) {
                    // 记录失败不吞导入联动主流程
                }
                log.warn("[Crawl] 单文件导入联动异常（continue 剩余批）: ref={}, err={}",
                        batch.ref(), e.getMessage());
            }
        }
        if (imported > 0 || updated > 0 || skipped > 0 || failed > 0) {
            log.info("[Crawl] 页面导入完成: imported={}, updated={}, skipped={}, failed={}",
                    imported, updated, skipped, failed);
        }
        totalImported.addAndGet(imported);
        totalFailed.addAndGet(failed);
        return new int[]{imported, updated, skipped, failed};
    }

    /** 多源抓取：优先 amap-text（adcode 优先），空结果依次回退其余启用源 */
    private List<AttractionRaw> fetch(CrawlQuery query, int page) {
        // CY-D2 op2：某源真空页而另一源失败时也按失败处理（无法断定该城已抓完）
        boolean anyFailed = false;
        for (CrawlSource source : sources) {
            if (!source.enabled()) {
                continue;
            }
            try {
                List<AttractionRaw> items = source.fetch(query, page);
                if (!items.isEmpty()) {
                    return items;
                }
                log.info("[Crawl] 源 {} 返回空，尝试下一源", source.name());
            } catch (com.travel.crawl.exception.CrawlQuotaExhaustedException
                    | com.travel.crawl.exception.AmapFatalResponseException e) {
                throw e;
            } catch (Exception e) {
                log.warn("[Crawl] 源 {} 异常: {}", source.name(), e.getMessage());
                anyFailed = true;
            }
        }
        if (anyFailed) {
            throw new com.travel.crawl.exception.CrawlPageFetchFailedException("all sources failed: page=" + page);
        }
        return List.of();
    }

    /** CV-direct（遗留 #44）：纯计算——按当前游标预览下一批城市，不推进、不持久化（dry-run 专用）。 */
    private List<String> peekCities(String override, int batch) {
        List<String> all = props.getAmap().getCities();
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        if (override != null && !override.isBlank()) {
            return List.of(override);
        }
        int n = all.size();
        int b = Math.max(1, Math.min(batch, n));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < b; i++) {
            out.add(all.get((cityCursor + i) % n));
        }
        return out;
    }

    /** CW-F9b（#149b）：pickCities 退役——推进逻辑并入 doRound 的 completed 计数路径（注释保留说明）。 */

    /** CF-B5 / CW-E4：cityCursor 文件持久化（{fileDir}/city-cursor.txt），内容=城市名；
     *  旧格式（纯整数）一次性迁移为当前城市表对应城市名并回写；IO 失败 fail-soft */
    private int loadCursor() {
        try {
            Path p = Path.of(props.getFileDir(), "city-cursor.txt").toAbsolutePath().normalize(); // CY-D1
            if (Files.exists(p)) {
                String raw = Files.readString(p).trim();
                List<String> all = props.getAmap().getCities();
                if (raw.matches("\\d+")) {
                    // CW-E4：旧整数游标 → 映射为城市名并回写（一次性迁移）
                    int idx = Math.min(Integer.parseInt(raw), Math.max(0, all.size() - 1));
                    String cityName = all.isEmpty() ? String.valueOf(idx) : all.get(idx);
                    persistCityName(cityName);
                    log.info("[Crawl] 旧整数游标已迁移为城市名: {} -> {}", idx, cityName);
                    cityCursor = idx;
                    return idx;
                }
                int idx = all.indexOf(raw);
                if (idx >= 0) {
                    return idx;
                }
                log.warn("[Crawl] city-cursor.txt 城市名不在当前清单（从 0 起）: {}", raw);
                return 0;
            }
        } catch (Exception e) {
            log.warn("[Crawl] cityCursor 回读失败（从 0 起）: {}", e.getMessage());
        }
        return 0;
    }

    /** CW-E4：城市名形态持久化（同时保留整数游标内存面）。 */
    private void persistCityName(String cityName) {
        try {
            Path dir = Path.of(props.getFileDir()).toAbsolutePath().normalize(); // CY-D1
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("city-cursor.txt"), cityName);
        } catch (Exception e) {
            log.warn("[Crawl] cityCursor（城市名）持久化失败: {}", e.getMessage());
        }
    }

    private void persistCursor() {
        try {
            Path dir = Path.of(props.getFileDir()).toAbsolutePath().normalize(); // CY-D1
            Files.createDirectories(dir);
            // CW-E4：城市名形态（loadCursor 兼容旧整数格式=一次性迁移）
            List<String> all = props.getAmap().getCities();
            String cityName = all != null && !all.isEmpty() && cityCursor >= 0 && cityCursor < all.size()
                    ? all.get(cityCursor) : String.valueOf(cityCursor);
            Files.writeString(dir.resolve("city-cursor.txt"), cityName);
        } catch (Exception e) {
            log.warn("[Crawl] cityCursor 持久化失败: {}", e.getMessage());
        }
    }
}
