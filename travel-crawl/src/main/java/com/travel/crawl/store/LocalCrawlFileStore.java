package com.travel.crawl.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.type.CollectionType;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import com.travel.crawl.util.Normalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 本地文件实现：命名 {0|1}_{yyyyMMddHHmmss}_attractions_raws.json，原子写 + 串行锁。 */
@Slf4j
@Component
public class LocalCrawlFileStore implements CrawlFileStore {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String PREFIX = "attractions_raws.json";

    private final Path dir;
    private final Normalizer normalizer;
    private final ObjectMapper mapper;
    private final Object lock = new Object();
    /** CF-B5：毒丸死信阈值（0=旧行为不启用） */
    private final int deadLetterThreshold;
    /** CG-A6/R1-4：死信计数时机回滚键（true=旧行为：读取即计数；false=新行为：仅导入失败计数） */
    private final boolean deadLetterCountOnRead;

    public LocalCrawlFileStore(ObjectMapper mapper, CrawlProperties props, Normalizer normalizer) throws IOException {
        this.mapper = mapper;
        // CY-D1：目录单源 fail-fast——空配置=显性启动失败（消息指向环境键）
        String configured = props.getFileDir();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(
                    "travel.crawl.file-dir 未配置：请设置环境变量 ETL_IMPORT_BASE_DIR（绝对路径，与 travel-knowledge 导入目录共用）");
        }
        this.dir = Path.of(configured).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        this.normalizer = normalizer;
        this.deadLetterThreshold = props.getDeadLetterThreshold();
        this.deadLetterCountOnRead = props.isDeadLetterCountOnRead();
    }

    @Override
    public void append(List<AttractionRaw> items) throws IOException {
        if (items == null || items.isEmpty()) {
            return;
        }
        synchronized (lock) {
            Path target = latestPending();
            List<AttractionRaw> merged = new ArrayList<>();
            Map<String, AttractionRaw> byKey = new LinkedHashMap<>();
            if (target != null) {
                for (AttractionRaw it : readFile(target)) {
                    byKey.put(normalizer.dedupKey(it), it);
                }
            } else {
                target = dir.resolve("0_" + LocalDateTime.now().format(TS) + "_" + PREFIX);
            }
            for (AttractionRaw it : items) {
                byKey.put(normalizer.dedupKey(it), it);
            }
            merged.addAll(byKey.values());
            atomicWrite(target, merged);
            log.info("[CrawlFile] 追加完成: file={}, total={}", target.getFileName(), merged.size());
        }
    }

    @Override
    public List<PendingFile> readPending() throws IOException {
        List<PendingFile> out = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.filter(LocalCrawlFileStore::isPending).sorted().toList()) {
                // CG-A6/R1-4：计数时机回滚键——true=旧行为（读取即计数+阈值转死信，status 轮询灼烧预算）；
                // false（默认）=读取零副作用，预算由导入失败点（recordImportFailure）独占
                if (deadLetterCountOnRead && deadLetterThreshold > 0) {
                    int attempts = incrementAttempts(p);
                    if (attempts >= deadLetterThreshold) {
                        moveToDead(p);
                        continue;
                    }
                }
                out.add(new PendingFile(p, readFile(p)));
            }
        }
        return out;
    }

    /** CG-A6：零副作用待处理计数（仅列目录过滤前缀，不读内容不计数不移死信） */
    @Override
    public int countPending() {
        try (Stream<Path> stream = Files.list(dir)) {
            return (int) stream.filter(LocalCrawlFileStore::isPending).count();
        } catch (IOException e) {
            return 0;
        }
    }

    /** CG-A6/R1-4：导入失败计数（新语义：导入失败 ≥ 阈值转死信；旧模式（回滚键 true）空操作——
     *  读取计数独占预算，避免双计） */
    @Override
    public void recordImportFailure(Path p) {
        if (deadLetterCountOnRead || deadLetterThreshold <= 0) {
            return;
        }
        synchronized (lock) {
            if (!Files.isRegularFile(p) || !isPending(p)) {
                return;
            }
            int attempts = incrementAttempts(p);
            if (attempts >= deadLetterThreshold) {
                moveToDead(p);
            }
        }
    }

    /** CF-B5：sidecar 重试计数（{name}.cnt 文本），drain 即 +1；≥阈值由调用面转死信 */
    private int incrementAttempts(Path p) {
        Path cnt = p.resolveSibling(p.getFileName() + ".cnt");
        try {
            int attempts = 1;
            if (Files.exists(cnt)) {
                attempts = Integer.parseInt(Files.readString(cnt).trim()) + 1;
            }
            Files.writeString(cnt, String.valueOf(attempts));
            return attempts;
        } catch (IOException | NumberFormatException e) {
            log.warn("[CrawlFile] 重试计数失败（按 1 处理）: {}", e.getMessage());
            return 1;
        }
    }

    /** CV-B6（op3）：死信回放面统计——2_dead_* 文件数+POI 计数（dryRun 回显面）。 */
    public Map<String, Integer> deadReplayStats() {
        int files = 0;
        int pois = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.filter(this::isDead).sorted().toList()) {
                files++;
                try {
                    String body = Files.readString(p);
                    // 行内 POI 计数=JSON 数组元素数（逗号+1 粗计；解析失败按 1 计）
                    int commas = body.length() - body.replace(",", "").length();
                    pois += Math.max(1, commas + 1);
                } catch (Exception e) {
                    log.warn("[CrawlFile] 死信文件读取失败: {} err={}", p.getFileName(), e.getMessage());
                    pois += 1;
                }
            }
        } catch (IOException e) {
            log.warn("[CrawlFile] 死信目录枚举失败: {}", e.getMessage());
        }
        return Map.of("files", files, "pois", pois);
    }

    /** CV-B6（op3）：死信回放——2_dead_* 移回 0_*（重置回 pending 语义）并删 .cnt 旁车；
     *  移动失败逐条 WARN 跳过（幂等可重放）。@return 回放文件数。 */
    public int replayDead() {
        int replayed = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.filter(this::isDead).sorted().toList()) {
                try {
                    Path back = p.resolveSibling("0_" + p.getFileName().toString()
                            .substring("2_dead_".length()));
                    Files.move(p, back, StandardCopyOption.REPLACE_EXISTING);
                    Files.deleteIfExists(p.resolveSibling(p.getFileName() + ".cnt"));
                    replayed++;
                } catch (IOException e) {
                    log.warn("[CrawlFile] 死信回放失败（跳过）: {} err={}", p.getFileName(), e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("[CrawlFile] 死信目录枚举失败: {}", e.getMessage());
        }
        return replayed;
    }

    private boolean isDead(Path p) {
        return p.getFileName().toString().startsWith("2_dead_");
    }

    /** CF-B5：毒丸死信迁移 0_ → 2_dead_（sidecar 一并清理），不再重试 */
    private void moveToDead(Path p) {
        try {
            Path dead = p.resolveSibling("2_dead_" + p.getFileName().toString().substring(2));
            Files.move(p, dead, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(p.resolveSibling(p.getFileName() + ".cnt"));
            log.warn("[CrawlFile] 毒丸死信迁移（不再重试）: {} -> {}", p.getFileName(), dead.getFileName());
        } catch (IOException e) {
            log.warn("[CrawlFile] 死信迁移失败（保留待下轮）: {}", e.getMessage());
        }
    }

    @Override
    public void markDone(Path file) throws IOException {
        String name = file.getFileName().toString();
        if (!name.startsWith("0_")) {
            return;
        }
        Path target = file.resolveSibling("1_" + name.substring(2));
        Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".cnt"));
        log.info("[CrawlFile] 处理完成 0→1: {}", target.getFileName());
    }

    @Override
    public List<Path> listFiles() {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private Path latestPending() throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> pendings = stream.filter(LocalCrawlFileStore::isPending).sorted().toList();
            return pendings.isEmpty() ? null : pendings.get(pendings.size() - 1);
        }
    }

    private static boolean isPending(Path p) {
        String name = p.getFileName().toString();
        // CF-B5：排除 sidecar 重试计数文件（0_*.cnt 同以 0_ 开头，非数据面）
        return Files.isRegularFile(p) && name.startsWith("0_") && !name.endsWith(".cnt");
    }

    private List<AttractionRaw> readFile(Path p) throws IOException {
        if (Files.size(p) == 0) {
            return List.of();
        }
        CollectionType type = mapper.getTypeFactory()
                .constructCollectionType(List.class, AttractionRaw.class);
        List<AttractionRaw> list = mapper.readValue(p.toFile(), type);
        return list == null ? List.of() : list;
    }

    private void atomicWrite(Path target, List<AttractionRaw> items) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        mapper.writeValue(tmp.toFile(), items);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }
}
