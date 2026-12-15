package com.travel.knowledge.rag.expander;

import com.travel.common.util.PromptFiles;
import com.travel.knowledge.rag.model.QueryIntent;
import com.agentic.framework.rag.support.metrics.RagRoutingMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;

// BY-1a 键链修复（E-123）：原 BG-5"双读"披露失效注销——travel.* fallback 已随 BW-10 删除，且消费键自 BG 起
// 误写双 rag 前缀（agentic.rag.rag.*），任何源均不可投影出该形态（NamespaceBridge rewriteTarget 恰剥离双 rag 段），
// Nacos travel.rag.query.hyde.enabled=true 沦为死信；本单元勘误为单 rag 投影键，HydeKeyChainTest 端到端护航。
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * MR-D1：HyDE 假设答案改写器（文章 §3.2/§4.3 方法二）。
 *
 * <p>门控 {@code travel.rag.query.hyde.enabled}（默认 <b>false=关闭</b>，E-33）：关闭时
 * {@link #vectorQueryText} 原样返回 raw query（零 LLM 调用、零路径变更）；开启时用 light
 * 模型生成"假设性文档文本"作为<b>向量路（KNN）</b>检索文本，原 query 仍保留参与 BM25
 * （双路语义，由消费方 HybridRagStrategy 保证）。light 失败/空输出 fail-open 用原 query。</p>
 *
 * <p>Prompt 经 classpath {@code prompts/hyde_rewrite.st}（PromptFiles，knowledge 侧
 * prompt 单源；见方案 03 D1 修订 2026-09-18 自审裁决）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HydeQueryRewriter implements com.agentic.framework.rag.augment.QueryAugmenter {

    private final ChatModel lightModel;

    /** CK-C3：单选 mode 门（原 @Value hyde.enabled 退役=遮蔽语义消灭）——运行时读同一
     *  QueryAugment.mode（"hyde"/"both" 两态执行改写；@ConfigurationProperties 逐调用读=热更）。
     *  CQ-A2 生产接线：mode 单源=AgenticRagProperties.queryAugment.mode（宿主 HybridRagStrategy
     *  @PostConstruct wireHydeMode 注入，缺省 supplier=llm-expand 兜底不变）。 */
    private volatile java.util.function.Supplier<String> modeSupplier = () -> "llm-expand";

    /** CK-C3：mode 注入口（HybridRagStrategy 宿主经 ragProperties 传入；单测直设面）。 */
    public void setModeSupplier(java.util.function.Supplier<String> modeSupplier) {
        this.modeSupplier = java.util.Objects.requireNonNull(modeSupplier, "modeSupplier");
    }

    /** AO-1c：hyde LRU 缓存容量键（默认 256=缓存默认开=纯读优化（同 key 复用首次成功输出，GO-1b 三级链中间级）；0=关 E-33；包内可见=单测直设面）；CX-A2：直读业务键（原读 bridge 投影出的 agentic 形态=伪框架键） */
    @Value("${travel.rag.query.hyde.cache-size:256}")
    int cacheSize = 256;

    /** CY-F1：多假设条数（缺省 1=旧行为单段；模板 %d 占位符同源；@Value 单值字段带初始化值）。 */
    @Value("${travel.rag.query.hyde.assumptions:1}")
    private int assumptions = 1;

    /** CY-F1：assumptions 直设面（包级=单测直设）。 */
    void setAssumptions(int assumptions) {
        this.assumptions = assumptions;
    }

    /** CY-F1：领域门控（可选注入；null=不拦=旧行为，非 Spring 直构单测零影响）。 */
    @Autowired(required = false)
    private HydeQueryGate hydeQueryGate;

    /** CY-F1：门控直设面（包级=单测直设）。 */
    void setHydeQueryGate(HydeQueryGate gate) {
        this.hydeQueryGate = gate;
    }

    /** CC-2c②：缓存条目 TTL（毫秒）=1h——语料热更新（enrich 回写→ETL 重索引）后旧改写最长
     * 驻留 1h，改写重建成本可接受（E-127 正面时效性披露：过期后首次请求重建=改写对齐最新语料）。
     * 原 0=永不过期（AO-1c/BZ-1e 有意保留现状）随本批接线退役。 */
    static final long HYDE_CACHE_TTL_MS = 3_600_000L;

    /** AO-1c/BZ-1e：hyde 文本 LRU 收敛框架 LruTextCache（access-order 同构；key=raw query）。
     * CC-2c①：容量取注入的 cacheSize 字段（原字段初始化器硬编码 256 退役——字段初始化器
     * 先于 @Value 注入执行，配置面被吞）；惰性构造=直构单测路径 @PostConstruct 不触发（r9 判例），
     * 首次使用时按当时 cacheSize 构建；TTL=HYDE_CACHE_TTL_MS（过期惰性清除由框架侧锁定）。 */
    private com.agentic.framework.rag.support.cache.LruTextCache cache;

    private com.agentic.framework.rag.support.cache.LruTextCache cache() {
        if (cache == null) {
            cache = new com.agentic.framework.rag.support.cache.LruTextCache(cacheSize, HYDE_CACHE_TTL_MS);
        }
        return cache;
    }

    /** AO-1c：hyde 缓存命中观测挂点（optional 注入=AJ-1b QU 同款，缺省 null=未绑定时跳过） */
    private RagRoutingMetrics ragMetrics;

    @Autowired(required = false)
    void setRagMetrics(RagRoutingMetrics ragMetrics) {
        this.ragMetrics = ragMetrics;
    }

    /** CJ-gateA/E-145：hyde 门控只读访问器——HybridRagStrategy 掩蔽告警（CJ-A5）经此读键，
     *  替代策略侧新增 agentic.* @Value 镜像（键属主=本类在 E-145 九文件白名单内，
     *  策略侧镜像=白名单外 FAIL 实锚）。 */
    public boolean isHydeEnabled() {
        String mode = modeSupplier.get();
        return "hyde".equalsIgnoreCase(mode) || "both".equalsIgnoreCase(mode);
    }

    /** CY-F1：领域门控代理面（shouldRun=gate.shouldHyde；门控 bean 经 setter 注入，缺 null=不拦=旧行为）。 */
    public boolean shouldRun(QueryIntent intent) {
        return hydeQueryGate == null || hydeQueryGate.shouldHyde(intent == null ? "" : intent.rawQuery());
    }

    /**
     * CY-F1：多假设文本入口（shouldRun 为真时由宿主调用；复用 vectorQueryText 缓存链，
     * augment 返回多段后按 assumptions 截取——首行语义与 vectorQueryText 一致）。
     */
    public List<String> assumptionTexts(QueryIntent intent) {
        if (!isHydeEnabled()) {
            return List.of(intent == null ? "" : intent.rawQuery());
        }
        String raw = intent == null ? "" : intent.rawQuery();
        if (raw == null || raw.isBlank()) {
            return List.of("");
        }
        return augmentSafely(raw);
    }

    /**
     * 向量路检索文本：关闭/fail-open → 原 query；开启 → light 假设性文档文本（trim；CY-F1=多段首行）。
     */
    public String vectorQueryText(QueryIntent intent) {
        String raw = intent == null ? "" : intent.rawQuery();
        if (!isHydeEnabled() || raw == null || raw.isBlank()) {
            return raw == null ? "" : raw;
        }
        // AO-1c（GO-1b）：hyde LRU 缓存——命中=零 LLM（三级缓存链 intent→hyde→vector 中间级）；
        // 键 0=关零交互零计数（E-33）
        if (cacheSize > 0) {
            String cached = cache().get(raw);
            if (cached != null) {
                if (ragMetrics != null) {
                    ragMetrics.recordHydeCacheHit();
                }
                return cached;
            }
            if (ragMetrics != null) {
                ragMetrics.recordHydeCacheMiss();
            }
        }
        return augmentSafely(raw).get(0);
    }

    // ==================== BZ-1e：QueryAugmenter SPI 桥（业务语义留本类，骨架供 fail-open/超时） ====================

    @Override
    public Mode mode() {
        return Mode.HYDE;
    }

    /** CN-K1b：围栏开关（travel.guard.user-fence.enabled）。CT-audit1（D1 扩展）：码内默认 true=safe-by-default（CT-D1 判据同款；yml 显式 true=覆写位，删键不再静默回退）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /** 开关覆盖面（包级=单测直设）。 */
    void setUserFenceEnabled(boolean enabled) {
        this.userFenceEnabled = enabled;
    }

    /** HYDE 多假设增强（CY-F1）：LLM 假设文本按行拆多段（blank→fallback 不缓存，仅成功入 LruTextCache 且缓存存整段原文）。 */
    @Override
    public List<String> augment(String rawQuery) {
            // CN-K1b：用户段围栏统一（QU 面 :228-231 内联三元=本模块复用形态——UserFence 类在
            // chat-domain，knowledge 不依赖 chat-domain；fenceOn=false=字节等值）
            String fencedQuery = userFenceEnabled?
                    com.agentic.framework.core.content.UserFence.SYSTEM_HINT + com.agentic.framework.core.content.UserFence.fence(rawQuery)
                    : rawQuery;
        // CY-F1：模板三占位符（%d %s %d）——计划片段原写两实参系笔误（第三 %d 无实参=运行时
        // MissingFormatArgument，E3a 同款判例），实证修正为三实参
        String hypothetical = lightModel.call(PromptFiles.get("hyde_rewrite").formatted(assumptions, fencedQuery, assumptions));
        if (hypothetical == null || hypothetical.isBlank()) {
            log.info("[HydeRewrite] blank output, fallback to raw query (len={})", rawQuery.length());
            return List.of(rawQuery);
        }
        // 二次审批补观测（2026-09-18）：门控开启后无日志无法确认生效——授权新前缀
        log.info("[HydeRewrite] invoked, rawLen={} rewrittenLen={}", rawQuery.length(), hypothetical.trim().length());
        // AO-1c：仅成功结果可缓存（P0㉑）——blank/fail-open 回退路径到不了此处（缓存存整段原文，CY-F1 保持）
        if (cacheSize > 0) {
            cache().put(rawQuery, hypothetical.trim());
        }
        // CY-F1：按行拆多段（trim、滤空、limit assumptions；=1 即旧行为单段）
        java.util.List<String> parts = java.util.Arrays.stream(hypothetical.split("\\R")).map(String::trim)
                .filter(s -> !s.isEmpty()).limit(Math.max(1, assumptions)).toList();
        return parts.isEmpty() ? List.of(rawQuery) : parts;
    }

    /** CA-1c：hyde 有界超时（毫秒），与 {@link LlmQueryExpander#VARIANT_TIMEOUT_MS} 同值对齐。 */
    static final long HYDE_TIMEOUT_MS = 10_000L;

    /**
     * CA-1c（R1-5 行为变化披露）：timeoutMs 0→10s 有界化。BZ-1e 曾保守保留 0
     * （"timeout stays 0 for byte-parity"）；本批收敛——与 LlmQueryExpander.VARIANT_TIMEOUT_MS
     * (10_000) 对齐，上游 300s 保险丝兜底下，极端悬挂从无限阻塞变 10s 有界后 fail-open
     * 用原 query（正常路径零差异：实弹 423ms≪10s；fail-open 语义不变）。
     */
    @Override
    public long timeoutMs() {
        return HYDE_TIMEOUT_MS;
    }

    @Override
    public List<String> fallback(String rawQuery, Throwable cause) {
        if (cause != null) {
            log.info("[HydeRewrite] fail-open, fallback to raw query: {}", cause.getMessage());
            com.agentic.framework.core.observe.DegradationRecorder.shared().record("hyde_fallback");   // CX-B6：降级计数（fail-open 语义不变）
        }
        return List.of(rawQuery);
    }
}
