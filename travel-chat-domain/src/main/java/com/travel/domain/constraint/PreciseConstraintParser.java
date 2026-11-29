package com.travel.domain.constraint;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CL-E2：精确约束抽取器（fail-closed）——few-shot 模板外置（travel-memory prompts/
 * constraint_extract.st，PromptTemplates 既有机制复用）→ ChatModel（lightModel 角色，
 * AgentModelResolver 接线=盒 B）调用 → Jackson 严格 schema 解析（unknown 字段拒绝+
 * 数值范围校验）→ orTimeout 3s → 任何异常/超时/解析失败 = empty() 回落常规路径。
 *
 * <p>distanceKm 场景披露（方案预检条款）：ES attraction 索引无 geo_point 字段（无 mapping
 * 证据=本轮 grep 实锚零命中）→ sortBy 仅支持 rating/ticket_price，distance 显式
 * UNSUPPORTED（Spec 不留字段，模板规则 3 指示省略）。</p>
 */
@Slf4j
@Component
public class PreciseConstraintParser {

    /** CN-F0②（E-86）：类共享静态 MAPPER（FAIL_ON_UNKNOWN_PROPERTIES=true 配置面保持）。 */
    private static final ObjectMapper SHARED_MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    private static final long TIMEOUT_MS = 3_000L;

    private final ChatModel lightModel;
    private final PromptTemplates promptTemplates;
    private final ObjectMapper mapper;

    /** CN-K1a：用户段围栏开关（同 ChatIntentClassifier 面——committed true/码内默认 false 兜底）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /** 开关覆盖面（包级=单测直设）。 */
    void setUserFenceEnabled(boolean enabled) {
        this.userFenceEnabled = enabled;
    }

    public PreciseConstraintParser(ChatModel lightModel, PromptTemplates promptTemplates) {
        this.lightModel = lightModel;
        this.promptTemplates = promptTemplates;
        // CN-F0②（E-86）：类共享静态 MAPPER 赋值（每实例构造 retired，R22 四形态）
        this.mapper = SHARED_MAPPER;
    }

    /** 抽取入口（fail-closed：永不抛出，异常/超时/畸形/越界=empty()）。 */
    public ConstraintSpec parse(String query) {
        try {
            // CN-K1a：用户段围栏统一（QU 面先例同款——fenceOn=false=字节等值；null 先归一空串）
            String prompt = promptTemplates.load("constraint_extract")
                    .replace("{QUERY}", com.agentic.framework.core.content.UserFence
                            .wrap(userFenceEnabled, query == null ? "" : query));
            var future = java.util.concurrent.CompletableFuture
                    .supplyAsync(() -> lightModel.call(new Prompt(prompt)))
                    .orTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            String raw = future.get(TIMEOUT_MS + 500, TimeUnit.MILLISECONDS)
                    .getResult().getOutput().getText();
            return parseJson(raw);
        } catch (TimeoutException | java.util.concurrent.ExecutionException
                 | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.info("[ConstraintParser] 抽取失败/超时（fail-closed empty 回落）: {}", e.getMessage());
            return ConstraintSpec.empty();
        } catch (Exception e) {
            log.info("[ConstraintParser] 抽取异常（fail-closed empty 回落）: {}", e.getMessage());
            return ConstraintSpec.empty();
        }
    }

    /** 严格 schema 解析（unknown 拒绝+范围校验；畸形=empty）。包级=单测直连。 */
    ConstraintSpec parseJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return ConstraintSpec.empty();
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\{.*\\}", java.util.regex.Pattern.DOTALL).matcher(raw);
        if (!m.find()) {
            return ConstraintSpec.empty();
        }
        JsonNode node;
        try {
            node = mapper.readTree(m.group());
        } catch (Exception e) {
            return ConstraintSpec.empty();
        }
        if (!node.isObject() || node.isEmpty()) {
            return ConstraintSpec.empty();
        }
        // CL-E2 严格 schema：unknown 字段拒绝（手读 node 面不经 DataObject 反序列化，
        // 白名单显式校验=方案 unknown 拒绝语义的等价实现）
        java.util.Set<String> allowed = java.util.Set.of(
                "ticketPriceMax", "ratingMin", "freeOnly",
                "openHoursAfter", "openHoursBefore", "topN", "sortBy");
        for (java.util.Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            if (!allowed.contains(it.next())) {
                log.info("[ConstraintParser] unknown 字段拒绝（fail-closed）");
                return ConstraintSpec.empty();
            }
        }
        try {
            BigDecimal ticketPriceMax = numeric(node, "ticketPriceMax", BigDecimal.ZERO, new BigDecimal("10000"));
            BigDecimal ratingMin = numeric(node, "ratingMin", BigDecimal.ZERO, new BigDecimal("5"));
            Boolean freeOnly = boolField(node, "freeOnly");
            String after = time(node, "openHoursAfter");
            String before = time(node, "openHoursBefore");
            Integer topN = intField(node, "topN", 1, 50);
            String sortBy = stringEnum(node, "sortBy", "rating", "ticket_price");
            return new ConstraintSpec(ticketPriceMax, ratingMin, freeOnly,
                    after, before, topN, sortBy);
        } catch (Exception e) {
            log.info("[ConstraintParser] schema 校验失败（fail-closed）: {}", e.getMessage());
            return ConstraintSpec.empty();
        }
    }

    /** CM-F1：freeOnly 布尔面（true 字面接受；false/null=无该约束=不进 Spec 字段）。 */
    private Boolean boolField(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        return v.asBoolean(false) ? Boolean.TRUE : null;
    }

    private BigDecimal numeric(JsonNode node, String field, BigDecimal min, BigDecimal max) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        BigDecimal d = new BigDecimal(v.asText());
        if (d.compareTo(min) < 0 || d.compareTo(max) > 0) {
            throw new IllegalArgumentException(field + " 越界: " + d);
        }
        return d;
    }

    private Integer intField(JsonNode node, String field, int min, int max) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        int i = v.asInt();
        if (i < min || i > max) {
            throw new IllegalArgumentException(field + " 越界: " + i);
        }
        return i;
    }

    private String stringEnum(JsonNode node, String field, String... allowed) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText();
        for (String a : allowed) {
            if (a.equals(s)) {
                return s;
            }
        }
        throw new IllegalArgumentException(field + " 非法枚举: " + s);
    }

    private String time(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        String t = v.asText();
        if (!t.matches("([01]\\d|2[0-3]):[0-5]\\d")) {
            throw new IllegalArgumentException(field + " 时间格式非法: " + t);
        }
        return t;
    }
}
