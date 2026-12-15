package com.travel.knowledge.rag.expander;

import com.travel.common.util.PromptFiles;
import com.travel.knowledge.rag.model.QueryIntent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;

// BY-1a 键链修复（E-123）：原 BG-5"双读"披露失效注销——travel.* fallback 已随 BW-10 删除，且消费键自 BG 起
// 误写双 rag 前缀恒死信；本单元勘误为单 rag 投影键，HydeKeyChainTest 端到端护航。
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.agentic.framework.core.observe.DegradationRecorder;

/**
 * MR-D2：LLM 多 Query 扩展器（文章 §4.3 方法四/§7.1）。
 *
 * <p>门控 {@code travel.rag.query.llm-expand.enabled}（默认 <b>false</b>，E-33）：
 * bean 无条件注册（CK-C3 起装配门退役），运行时经 QueryAugment.mode 分派消费
 * （未命中 llm-expand/both 即短路=关闭）；消费方 HybridRagStrategy 以 optional 注入消费：
 * 未注入=现状单路。</p>
 *
 * <p>{@link #variantsOf}：light 生成 N 个检索变体（N=variants，默认 3，夹逼 1~5）；
 * light 失败/解析失败/空输出 fail-open 返回单变体（原 query）。多路检索与 RRFusion
 * 合并由消费方执行（复用 G11 既有融合能力）。</p>
 *
 * <p>Prompt 经 classpath {@code prompts/query_multi_expand.st}（PromptFiles；落点见
 * 方案 03 D1 修订 2026-09-18 自审裁决——knowledge 侧 prompt 单源）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component
// CK-C3：装配门退役——bean 无条件注册（分派面改运行时 mode 短路=knnMultiQuery 四值分派消费）；
// 键热更（@ConfigurationProperties 逐调用读）替代装配门重启语义（G-23）
public class LlmQueryExpander implements QueryExpander, com.agentic.framework.rag.augment.QueryAugmenter {

    /** E-86③（BJ-1 2026-10-10）：类级 static final 单例披露——框架静态工具形态，
     * 字段形态核验为 static（R17 分派③）；CR-B4：new ObjectMapper() → JsonUtils.getMapper()
     * 单源收敛（WritebackEventPublisher:43 先例同款；JavaTimeModule 配置同构），解析面不变。 */
    private static final ObjectMapper JSON = com.travel.common.util.JsonUtils.getMapper();

    private final ChatModel lightModel;

    @Value("${travel.rag.query.llm-expand.variants:3}")
    private int variants;

    public LlmQueryExpander(@Qualifier("lightModel") ChatModel lightModel) {
        this.lightModel = lightModel;
    }

    /** 配置面（单测注入用；生产由 @Value 绑定） */
    void setVariants(int variants) {
        this.variants = variants;
    }

    /** QueryExpander SPI 兼容面：变体合并为单检索文本（供 AbstractRagStrategy 可选注入链） */
    @Override
    public String expand(QueryIntent intent) {
        List<String> vs = variantsOf(intent);
        return String.join(" ", vs);
    }

    /**
     * 多 Query 变体：light 失败/解析失败/空输出 → fail-open 单变体（原 query）。
     */
    public List<String> variantsOf(QueryIntent intent) {
        String raw = intent == null ? "" : intent.rawQuery();
        if (raw == null || raw.isBlank()) {
            return List.of(raw == null ? "" : raw);
        }
        // BZ-1e（R9-3/R6-3）：变体扩展走框架骨架统一入口——超时常量补齐原缺失防护面
        // （异常 fail-open 语义原样，日志保留于 fallback）
        return augmentSafely(raw);
    }

    // ==================== BZ-1e：QueryAugmenter SPI 桥 ====================

    @Override
    public Mode mode() {
        return Mode.VARIANT;
    }

    /** CN-K1b：围栏开关（同 HydeQueryRewriter 面；码内默认 false=字节等值）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /** 开关覆盖面（包级=单测直设）。 */
    void setUserFenceEnabled(boolean enabled) {
        this.userFenceEnabled = enabled;
    }

    // ==================== CV-E3（op1）：LRU+TTL 缓存 + 温度键 ====================

    /** CV-E3：扩展缓存开关（默认 false=现行为零缓存；A/B 归审计段） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.expand-cache-enabled:false}")
    private boolean expandCacheEnabled;

    /** 缓存容量（默认 256=HyDE 同族缺省；CX-A2：直读业务键=伪框架键归位） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.query.llm-expand.cache-size:256}")
    int expandCacheSize = 256;

    /** 缓存 TTL=1h（HyDE 同族；语料热更新后改写过期重建面一致） */
    static final long EXPAND_CACHE_TTL_MS = 3_600_000L;

    /** CV-E3：温度键（缺省 -1=不传=沿用模型默认；置 0=确定性输出；字段初始化 -1=
     *  直构单测零值防御判例——double 缺省 0.0 会误激活 Prompt 路破坏既有直构测试族） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.query-augment.expand-temperature:-1.0}")
    private double expandTemperature = -1.0;

    private com.agentic.framework.rag.support.cache.LruTextCache expandCache;

    private com.agentic.framework.rag.support.cache.LruTextCache expandCache() {
        if (expandCache == null) {
            expandCache = new com.agentic.framework.rag.support.cache.LruTextCache(
                    expandCacheSize, EXPAND_CACHE_TTL_MS);
        }
        return expandCache;
    }

    /** 包级=单测直设面 */
    void setExpandCacheEnabled(boolean enabled) {
        this.expandCacheEnabled = enabled;
    }

    /** CY-A6：原问句恒为首个查询变体（travel.rag.query.llm-expand.raw-first-enabled，默认 true；false=旧行为）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.query.llm-expand.raw-first-enabled:true}")
    private boolean rawFirstEnabled = true;

    /** 包级=单测直设面 */
    void setRawFirstEnabled(boolean v) {
        this.rawFirstEnabled = v;
    }

    /** 多变体扩展：无 JSON/空数组→单变体（原 query），异常上抛由骨架 fail-open 承接。 */
    @Override
    public List<String> augment(String rawQuery) {
        {
            int n = Math.max(1, Math.min(variants, 5));
            // CN-K1b：用户段围栏统一（QU 面内联三元复用形态；fenceOn=false=字节等值）
            String fencedQuery = userFenceEnabled?
                    com.agentic.framework.core.content.UserFence.SYSTEM_HINT + com.agentic.framework.core.content.UserFence.fence(rawQuery)
                    : rawQuery;
            // CV-E3：缓存读（键=原始问句+变体数；开关关=直走模型=现行为）
            String cacheKey = rawQuery + "|v" + n;
            if (expandCacheEnabled) {
                String hit = expandCache().get(cacheKey);
                if (hit != null) {
                    List<String> cached = parseVariants(hit, rawQuery);
                    if (!cached.isEmpty()) {
                        log.info("[LlmQueryExpand] cache hit, variants={}", cached.size());
                        return cached;
                    }
                }
            }
            String out = callExpandModel(n, fencedQuery);
            Matcher m = Pattern.compile("\\{.*}", Pattern.DOTALL).matcher(out);
            if (!m.find()) {
                // 二次审批修复补观测（2026-09-18）：原实现此路径静默——提示词曾要求纯文本行而
                // 解析器期望 JSON，格式永不相交致门控开启也永远单变体（.st 已同步改 JSON 输出）
                log.info("[LlmQueryExpand] no-json in model output (len={}), single variant", out == null ? -1 : out.length());
                DegradationRecorder.shared().record("expand_single_variant");
                return List.of(rawQuery);
            }
            JsonNode root;
            try {
                root = JSON.readTree(m.group());
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                // 原 try/catch 收敛骨架后本路径就地承接（日志与单变体语义=原 catch 面逐字节）
                log.info("[LlmQueryExpand] fail-open, single variant: {}", e.getMessage());
                DegradationRecorder.shared().record("expand_single_variant");
                return List.of(rawQuery);
            }
            JsonNode arr = root.get("variants");
            List<String> list = new ArrayList<>();
            if (arr != null && arr.isArray()) {
                arr.forEach(node -> {
                    String v = node.asText("");
                    if (!v.isBlank()) {
                        list.add(v.trim());
                    }
                });
            }
            if (!list.isEmpty()) {
                // 二次审批补观测（2026-09-18）：授权新前缀，门控开启后可从日志确认生效
                log.info("[LlmQueryExpand] invoked, variants={} rawLen={}", list.size(), rawQuery.length());
                // CV-E3：缓存写（开关开时序列化变体列表）
                if (expandCacheEnabled) {
                    try {
                        expandCache().put(cacheKey, JSON.writeValueAsString(list));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                        log.info("[LlmQueryExpand] cache write skipped: {}", e.getMessage());
                    }
                }
            } else {
                log.info("[LlmQueryExpand] empty variants array, single variant");
                DegradationRecorder.shared().record("expand_single_variant");
            }
            // CY-A6：原问句恒为首个变体（模型变体不含原句时前置；rawFirstEnabled=false=旧行为）
            if (rawFirstEnabled && !list.isEmpty() && !list.get(0).trim().equals(rawQuery.trim())) {
                java.util.List<String> withRaw = new java.util.ArrayList<>(list.size() + 1);
                withRaw.add(rawQuery.trim());
                withRaw.addAll(list);
                return List.copyOf(withRaw);
            }
            return list.isEmpty() ? List.of(rawQuery) : list;
        }
    }

    /** CV-E3：模型调用（温度键≥0=Prompt+ChatOptions 温度；缺省=纯文本=模型默认）。 */
    private String callExpandModel(int n, String fencedQuery) {
        String text = PromptFiles.get("query_multi_expand").formatted(n, fencedQuery, n);
        if (expandTemperature < 0) {
            return lightModel.call(text); // 缺省=不传=沿用模型默认
        }
        var options = org.springframework.ai.chat.prompt.ChatOptions.builder()
                .temperature(expandTemperature).build();
        var resp = lightModel.call(new org.springframework.ai.chat.prompt.Prompt(text, options));
        return resp == null || resp.getResult() == null || resp.getResult().getOutput() == null
                ? "" : resp.getResult().getOutput().getText();
    }

    /** CV-E3：变体列表解析（缓存命中面与模型输出面共用）。 */
    private List<String> parseVariants(String out, String rawQuery) {
        // 提取面双形态：模型输出=围栏内 {…} 对象；缓存载体=裸数组（writeValueAsString(list)）
        String json = out;
        if (out.trim().startsWith("{")) {
            Matcher m = Pattern.compile("\\{.*}", Pattern.DOTALL).matcher(out);
            if (!m.find()) {
                return List.of(rawQuery);
            }
            json = m.group();
        }
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return List.of(rawQuery);
        }
        JsonNode arr = root.isArray() ? root : root.get("variants");
        List<String> list = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            arr.forEach(node -> {
                String v = node.asText("");
                if (!v.isBlank()) {
                    list.add(v.trim());
                }
            });
        }
        // CY-A6：原问句恒为首个变体（缓存命中路径同规则；rawFirstEnabled=false=旧行为）
        if (rawFirstEnabled && !list.isEmpty() && !list.get(0).trim().equals(rawQuery.trim())) {
            java.util.List<String> withRaw = new java.util.ArrayList<>(list.size() + 1);
            withRaw.add(rawQuery.trim());
            withRaw.addAll(list);
            return List.copyOf(withRaw);
        }
        return list.isEmpty() ? List.of(rawQuery) : list;
    }

    /** 超时常量（R6-3 无新键）：light 单调用秒级 P99，10s 覆盖多变体生成且远低于上游 300s 保险丝。 */
    static final long VARIANT_TIMEOUT_MS = 10_000L;

    @Override
    public long timeoutMs() {
        return VARIANT_TIMEOUT_MS;
    }

    @Override
    public List<String> fallback(String rawQuery, Throwable cause) {
        log.info("[LlmQueryExpand] fail-open, single variant: {}", cause == null ? null : cause.getMessage());
        return List.of(rawQuery);
    }
}
