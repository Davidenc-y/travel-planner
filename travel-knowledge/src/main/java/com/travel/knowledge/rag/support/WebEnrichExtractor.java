package com.travel.knowledge.rag.support;

import com.agentic.framework.rag.websearch.WebSearchPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.travel.common.util.OpenHoursParser;
import com.travel.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;

import java.util.List;
import java.util.Optional;

/**
 * M8-4：web 搜索结果结构化抽取（lightModel + 确定性校验）。
 *
 * <p>复用 QueryUnderstanding 的「LLM 抽取 + 确定性校验」模式：</p>
 * <ul>
 *   <li>搜索<b>原文不进 prompt</b>（只进抽取器输入），抽取结果过高危词检测
 *       （PromptInjectionRule 同款语义，本地轻量实现）；</li>
 *   <li>openHours 必须匹配可解析格式、ticketPrice 必须为非负数——校验失败整体丢弃；
 *       失败全部静默降级为 null（维持 Phase 1 null 语义，不阻塞主流程）。</li>
 * </ul>
 *
 * <p><b>BT-7a（L1 写入时防御）</b>：原始内容先 sanitize（剥 script/iframe/style+控制字符），
 * 输入侧高危/角色伪装命中即 fail-closed（不做 enrichment，调用方保留原字段）——
 * 高危词表代码级固化与 yml 运行时词表有意分离；回滚开关 travel.rag.enrichment.enabled
 * 在 AttractionEnricher 调用方沿用。</p>
 */
@Slf4j
public class WebEnrichExtractor {


    /** CM-A3：高危词编译产物（CQ-E2 改 boot 期装载的静态单源：checkExternalText 公共静态入口
     *  的消费链〔AttractionImportServiceImpl W-1 导入链〕签名零迁移——静态面持留；
     *  装载=嵌套 {@link HighRiskWordsYmlLoader} boot 期一次性执行，未装载态访问=ISE 显性失败）。 */
    private static volatile List<String> COMPILED_HIGH_RISK;

    /** CQ-E2：词表装载（public=跨包单测/装配面共用；空表 fail-fast=词表纪律 E-33 例外登记：
     *  值已 committed，删键即显性失败优于静默。可见性放宽机械披露在册——SanitizeTest 同族先例）。 */
    public static void loadHighRiskWords(String highRiskWords) {
        List<String> words = java.util.Arrays.stream(
                        (highRiskWords == null ? "" : highRiskWords).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (words.isEmpty()) {
            throw new IllegalStateException(
                    "travel.knowledge.enrich.high-risk-words 未配置（CQ-E2 fail-fast：词表纪律=空表显性失败禁静默）");
        }
        COMPILED_HIGH_RISK = com.agentic.framework.core.content.GuardTextNormalizer.compileMatchKeywords(
                words, "web-enrich.high-risk");
    }

    /** CT-E1⑥：角色伪装行首模式装载（yml 外移；静态 volatile 同族形态；空表 fail-fast 同纪律）。 */
    public static void loadRoleLinePrefixes(String prefixes) {
        List<String> items = java.util.Arrays.stream(
                        (prefixes == null ? "" : prefixes).split(","))
                .map(String::trim).filter(s1 -> !s1.isEmpty()).toList();
        if (items.isEmpty()) {
            throw new IllegalStateException(
                    "travel.knowledge.enrich.role-line-prefixes 未配置（CT-E1⑥ fail-fast：键面显性失败禁静默）");
        }
        COMPILED_ROLE_LINE_PREFIXES = List.copyOf(items);
    }

    /** CT-E1⑥：角色伪装行首模式（yml 外移承载；未装载态访问=ISE 显性失败）。 */
    private static volatile List<String> COMPILED_ROLE_LINE_PREFIXES;

    private static List<String> rolePrefixes() {
        List<String> v = COMPILED_ROLE_LINE_PREFIXES;
        if (v == null) {
            throw new IllegalStateException("role-line-prefixes 未装载（boot 期装载前置缺失）");
        }
        return v;
    }

    /** CQ-E2：yml 装配挂点（嵌套静态 @Configuration=宿主类随组件扫描注册，零新生产文件=白名单收敛；
     *  boot 期一次装载；键缺失/空表→ISE→boot 显性失败）。 */
    @org.springframework.context.annotation.Configuration
    static class HighRiskWordsYmlLoader {
        @org.springframework.beans.factory.annotation.Value(
                "${travel.knowledge.enrich.high-risk-words:}")
        private String highRiskWords;

        @org.springframework.beans.factory.annotation.Value(
                "${travel.knowledge.enrich.role-line-prefixes:}")
        private String roleLinePrefixes;

        @jakarta.annotation.PostConstruct
        void load() {
            loadHighRiskWords(highRiskWords);
            loadRoleLinePrefixes(roleLinePrefixes);
        }
    }


    /** 抽取结果（校验通过才返回）——J-2a 加 description 字段 */
    /** CV-B6（op4）：主体名校验开关（travel.enrich.subject-check.enabled，默认 true）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.enrich.subject-check.enabled:true}")
    private boolean subjectCheckEnabled = true;

    /** CV-B6（op4）：主体名不匹配丢弃计数（观测面）。 */
    private final java.util.concurrent.atomic.AtomicLong subjectMismatchCount =
            new java.util.concurrent.atomic.AtomicLong();

    public long subjectMismatchCount() {
        return subjectMismatchCount.get();
    }

    /** CV-B6（op4）：主体匹配——去括号主名或其全称子串出现在描述中（yml 别名面
     *  query-understanding.city-aliases 结构随审计段接线；单测经 setter 注入别名表）。 */
    static boolean subjectMatches(String name, String description) {
        if (name == null || description == null) {
            return false;
        }
        String subject = name.replaceAll("[（(].*?[)）]", "").trim();
        if (subject.isEmpty()) {
            subject = name.trim();
        }
        return description.contains(subject);
    }

    public record EnrichedFields(String openHours, Double ticketPrice, String description) {
    }

    /**
     * 从搜索结果抽取开放时间/门票价格；lightModel 未注入或校验失败返回 empty。
     */
    public Optional<EnrichedFields> extract(ChatModel lightModel,
                                            String name, String city,
                                            WebSearchPort.WebSearchResult result) {
        if (lightModel == null || result == null) {
            return Optional.empty();
        }
        String raw = (result.snippet() == null ? "" : result.snippet())
                + (result.title() == null ? "" : " " + result.title());
        if (raw.isBlank()) {
            return Optional.empty();
        }
        String text = sanitize(raw);
        if (containsHighRisk(text)) {
            // BT-7a：输入侧 fail-closed——原始内容预校验命中即不做 enrichment，调用方保留原字段
            log.warn("[WebEnrich] 输入预校验命中高危词/角色伪装，fail-closed: name={}", name);
            return Optional.empty();
        }
        try {
            String prompt = """
                    你是旅游信息抽取器。从搜索结果中抽取景点的开放时间、门票价格和景点描述，只输出 JSON。
                    景点：%s（%s）
                    搜索文本：%s
                    输出格式：{"openHours": "格式如 09:00-17:00 或 全天，未提及填 null", "ticketPrice": 数字元，未提及填 null", "description": "用50字以内总结该景点在搜索文本中的核心特色，未提及填 null"}
                    约束：只从搜索文本提取，不得编造；无法确定填 null。description 必须来自搜索原文的概括。
                    """.formatted(name, city == null ? "" : city, text);
            String response = lightModel.call(prompt);
            JsonNode node = readJson(response);
            if (node == null) {
                return Optional.empty();
            }
            String openHours = node.hasNonNull("openHours") ? node.path("openHours").asText("") : "";
            Double ticketPrice = node.path("ticketPrice").isNumber()
                    ? node.path("ticketPrice").asDouble() : null;
            String description = node.hasNonNull("description")
                    ? node.path("description").asText("").trim() : "";
            if (description.length() > 200) {
                description = description.substring(0, 200);
            }
            EnrichedFields fields = new EnrichedFields(
                    openHours.isBlank() ? null : openHours.trim(),
                    ticketPrice,
                    description.isBlank() ? null : description);
            if (!validate(fields)) {
                log.warn("[WebEnrich] 抽取校验失败，丢弃: name={}, fields={}", name, fields);
                return Optional.empty();
            }
            // CV-B6（op4，#56 名称≠描述）：抽取描述须含景点名主体（去括号主名）或
            // 别名（开关默认 true；不含=丢弃+计数——张冠李戴防污染）
            if (subjectCheckEnabled && fields.description() != null
                    && !subjectMatches(name, fields.description())) {
                subjectMismatchCount.incrementAndGet();
                log.warn("[WebEnrich] 描述主体名校验不过（丢弃）: name={}, descHead={}",
                        name, fields.description().substring(0,
                                Math.min(20, fields.description().length())));
                return Optional.empty();
            }
            return Optional.of(fields);
        } catch (Exception e) {
            log.warn("[WebEnrich] 抽取失败，静默降级: name={}, err={}", name, e.getMessage());
            return Optional.empty();
        }
    }

    private static JsonNode readJson(String response) {
        if (response == null) {
            return null;
        }
        int start = response.indexOf('{');
        int end = response.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return JsonUtils.getMapper().readTree(response.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean validate(EnrichedFields fields) {
        if (fields.openHours() != null
                && (OpenHoursParser.parse(fields.openHours()).isEmpty()
                        || containsHighRisk(fields.openHours()))) {
            return false;
        }
        // BU-14①：description 与 openHours 同法复检——命中即整条丢弃 fail-closed
        // （正常描述误报=丢弃富化保原字段，BT-7a 已披露同族代价；L1 输出侧补口终态）
        if (fields.description() != null && containsHighRisk(fields.description())) {
            return false;
        }
        if (fields.ticketPrice() != null
                && (fields.ticketPrice() < 0 || fields.ticketPrice() > 10000
                        || Double.isNaN(fields.ticketPrice()))) {
            return false;
        }
        return true;
    }

    /** BT-7a：原始内容预校验——剥 script/iframe/style 标签（配对块+孤儿标签）+C0 控制字符（保留 	

）。
     *  private→包私有=可见性放宽机械披露（同包测试执法用）。 */
    static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = raw;
        for (String tag : new String[]{"script", "iframe", "style"}) {
            s = s.replaceAll("(?is)<" + tag + "\\b[^>]*>.*?</" + tag + "\\s*>", " ");
        }
        s = s.replaceAll("(?is)</?(?:script|iframe|style)\\b[^>]*>", " ");
        return s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]", " ");
    }

    /** 高危判定（BT-7a 起大小写不敏感+角色伪装行首模式；private→包私有=可见性放宽机械披露）。
     * CH-B3：匹配副本经 GuardTextNormalizer（NFKC 折叠+零宽剥离）——全角/零宽伪装的
     * 高危词与角色行首模式不再漏拦；判定语义（contains/行首 startsWith）不变。 */
    static boolean containsHighRisk(String value) {
        // CQ-E2：未装载态=ISE 显性（直构测试须先 loadHighRiskWords；boot 由 Loader 保证）
        List<String> compiled = COMPILED_HIGH_RISK;
        if (compiled == null) {
            throw new IllegalStateException(
                    "web-enrich.high-risk 词表未装载（CQ-E2：boot 由 HighRiskWordsYmlLoader 装载；直构测试须先 loadHighRiskWords）");
        }
        String v = com.agentic.framework.core.content.GuardTextNormalizer
                .normalizeForMatch(value == null ? "" : value).toLowerCase(); // CJ-D2/E-159：匹配副本同步切（自声明匹配专用）
        // CM-A3：kw 侧已编译预归一（与旧逐词归一等值；逐词子串判定保持）
        if (compiled.stream().anyMatch(v::contains)) {
            return true;
        }
        for (String line : v.split("\\r?\\n")) {
            String t = line.strip();
            for (String p : rolePrefixes()) {
                if (t.startsWith(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * CE-D2：外部文本入库面公共单入口（R4-4——不复制词表不建第二实现，直接静态调用）。
     * 语义=先清洗（剥 script/iframe/style+控制符）后判定：命中高危返回 null=调用方拒入
     * （fail-closed，BT-7a 同语义）；null/空白原样返回（无可清表面）。
     */
    public static String checkExternalText(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String text = sanitize(raw);
        return containsHighRisk(text) ? null : text;
    }
}
