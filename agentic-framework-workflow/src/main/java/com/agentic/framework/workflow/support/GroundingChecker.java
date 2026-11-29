package com.agentic.framework.workflow.support;

import com.agentic.framework.core.util.JsonOps;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M8-2/BK-3b2：生成端确定性引用校验端口（R17 接口抽取——实现随宿主业务侧承载）。
 *
 * <p>延续 M7-8「确定性兜底优先」哲学：查询理解输入端已有 validateLlmType 锚定，
 * 本契约把同一思路扩展到<b>生成输出端</b>——校验子 Agent 输出的条目名是否落在
 * 检索候选集中，未命中即可能来自训练数据编造，写入 trace 观测（默认不阻断输出，
 * 避免「示例实体 vs 示例实体博物院」类名称模糊误伤可用性）。</p>
 *
 * <p>匹配策略：名称归一化（去常见后缀）+ 双向 contains，两者任一命中即算有据。
 * check/checkText/checkRetention 无实例状态=契约 default 实现；annotate 依赖
 * strict 模式开关（宿主侧绑定键，经 NamespaceBridge 投影），
 * 契约 default=关闭语义（原样返回），真实现由业务侧 @Value 装配 override。</p>
 */
public interface GroundingChecker {

    Logger LOG = LoggerFactory.getLogger(GroundingChecker.class);

    /** CK-C5：业务话术迁业务——default 空实现（空=不标注），业务实现覆盖返回现文案
     *  （框架零业务词；接口消费方经 unknownSourceMark() 取值）。 */
    default String unknownSourceMark() {
        return "";
    }

    /** CK-C5：后缀表迁业务——default 空表（normalize 语义=无后缀可剥），业务覆盖经
     *  nameSuffixes()（宿主侧绑定 yml 键）。 */
    default java.util.List<String> nameSuffixes() {
        return java.util.List.of();
    }

    /** M8-7：格式化文本行（编号/圆点列表）提取 */
    Pattern LINE_ITEM = Pattern.compile(
            "^\\s*(?:\\d+[.、)]|[-*•])\\s*(.*)$");

    /** BU-13②（R27）：非业务行前缀词表——default 方法（缺省空表=框架中性）；
     *  停用词=业务判断语义，业务实现覆盖注入（原常量词表迁业务实现）。 */
    default List<String> skipPrefixes() {
        return List.of();
    }

    /** CV-H4①：缺省中性行解析器（编号/项目符号+半角括注剥离；时间段前缀/全角括注=业务侧
     *  ResponseLineParser 实现承载——宿主业务校验器注册业务解析器）。 */
    ResponseLineParser NEUTRAL_LINE_PARSER = new ResponseLineParser() {
        @Override
        public boolean supports(String line) {
            return line != null && LINE_ITEM.matcher(line.trim()).matches();
        }

        @Override
        public List<String> extractNames(String line) {
            String trimmed = line == null ? "" : line.trim();
            java.util.regex.Matcher m = LINE_ITEM.matcher(trimmed);
            if (!m.matches()) {
                return List.of();
            }
            String item = m.group(1).trim();
            int paren = item.indexOf("(");
            if (paren > 0) {
                item = item.substring(0, paren).trim();
            }
            return item.isEmpty() ? List.of() : List.of(item);
        }
    };

    /** CV-H4①：行解析器可插拔缺省面（业务实现覆盖返回宿主渲染格式解析器）。 */
    default ResponseLineParser lineParser() {
        return NEUTRAL_LINE_PARSER;
    }

    /**
     * 校验子 Agent 输出 JSON 中引用的条目名是否落在候选集中。
     *
     * @param candidateNames 候选集条目名（宿主装配侧提供；空集=无候选，跳过校验）
     * @param outputJson     子 Agent 输出的业务节点数组（载体键面）JSON 文本（或含该数组的整段回答）
     * @return 校验报告；候选集为空或输出不可解析时按“未校验”返回（total=0）
     */
    default GroundingReport check(Set<String> candidateNames, String outputJson) {
        if (candidateNames == null || candidateNames.isEmpty() || outputJson == null
                || outputJson.isBlank()) {
            return new GroundingReport(List.of(), 0, 0, false);
        }
        List<String> names = extractNamesFromJsonArray(outputJson, skipPrefixes());
        return buildReport(candidateNames, names);
    }

    /**
     * M8-7：对<b>任意输出文本</b>做引用校验——兼容三种形态：
     * ① JSON 数组（原 check）；② 嵌套 JSON（计划结构 {@code groups[].items[].name} 载体键形态）；
     * ③ 格式化文本（宿主渲染器输出的编号/圆点列表）。
     *
     * <p>真实链路实证：聊天回答被渲染成「1. 条目（分类·…）」形态、候选条目 routePlan 是
     * 嵌套 days 结构，原 check 只能解析 JSON 数组元素 name，两处挂载点均静默跳过
     * （groundingRate 从未落库）。本方法统一收口提取后校验。</p>
     */
    default GroundingReport checkText(Set<String> candidateNames, String outputText) {
        if (candidateNames == null || candidateNames.isEmpty()
                || outputText == null || outputText.isBlank()) {
            return new GroundingReport(List.of(), 0, 0, false);
        }
        return buildReport(candidateNames, extractNames(outputText, skipPrefixes()));
    }

    /**
     * S-D1：未命中标注——逐行扫描（复用行提取与 matches 归一化），行内条目名存在
     * 未命中候选集者行尾追加"（非知识库来源，请核实）"。跳过行（备注/说明等非目标行）
     * 与已标注行不重复处理。契约 default=开关关闭语义（原样返回）；真实现由业务侧
     * strict 模式开关装配（宿主侧绑定键）。
     */
    default String annotate(Set<String> candidateNames, String outputText) {
        return outputText;
    }

    /**
     * M8-6：保留性校验（观测）——原宿主条目名集 vs 新输出条目名集，静默丢失率写 trace。
     *
     * @param previousNames 原宿主条目名集合
     * @param newNames      新输出条目名集合
     */
    default RetentionReport checkRetention(Set<String> previousNames, Set<String> newNames) {
        if (previousNames == null || previousNames.isEmpty()) {
            return new RetentionReport(List.of(), 0, 0);
        }
        if (newNames == null || newNames.isEmpty()) {
            return new RetentionReport(List.copyOf(previousNames), previousNames.size(), 0);
        }
        List<String> lost = previousNames.stream()
                .filter(p -> newNames.stream().noneMatch(n -> matches(p, n, this.nameSuffixes()))) // CK-C5：业务后缀表经实例覆盖面
                .toList();
        return new RetentionReport(lost, previousNames.size(), previousNames.size() - lost.size());
    }

    private static GroundingReport buildReport(Set<String> candidateNames, List<String> names) {
        if (names.isEmpty()) {
            return new GroundingReport(List.of(), 0, 0, false);
        }
        List<String> unmatched = new ArrayList<>();
        int matched = 0;
        for (String name : names) {
            if (matchedAny(candidateNames, name)) {
                matched++;
            } else {
                unmatched.add(name);
            }
        }
        return new GroundingReport(unmatched, names.size(), matched, true);
    }

    /** 从文本中提取 JSON 数组并解析每个元素的 name 字段（失败返回空列表）。
     *  CM-E4：原名 extractNames 与迁移面冲突（原名含业务词→extractNames 改名消歧），
     *  本私有面改名 extractNamesFromJsonArray（名外语义消歧；唯一消费点=check():70）。 */
    private static List<String> extractNamesFromJsonArray(String text, java.util.List<String> skipPrefixes) {
        try {
            String json = extractJsonArray(text);
            if (json == null) {
                return List.of();
            }
            List<?> list = JsonOps.fromJson(json, List.class);
            if (list == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("name") != null) {
                    names.add(String.valueOf(m.get("name")).trim());
                }
            }
            return names.stream().filter(n -> !n.isEmpty()).toList();
        } catch (Exception e) {
            LOG.debug("[Grounding] 输出 JSON 解析失败，跳过校验: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * M8-6：从任意 JSON 文本（对象/数组/散文混排）中递归提取条目名（name 字段）。
     * 用于宿主切片 → 原条目集（保留性校验）。
     */
    default List<String> extractNames(String text, java.util.List<String> skipPrefixes) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        // ① 纯 JSON（对象/数组/散文混排中的 JSON 数组）：递归提取 name
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    JsonOps.getMapper().readTree(text);
            if (root == null) {
                return List.of();
            }
            collectNames(root, names);
            if (!names.isEmpty()) {
                return List.copyOf(names);
            }
        } catch (Exception e) {
            // 非纯 JSON：继续走数组/文本行提取
        }
        // ② 散文混排中的 JSON 数组
        String json = extractJsonArray(text);
        if (json != null && !json.equals(text)) {
            try {
                List<?> list = JsonOps.fromJson(json, List.class);
                if (list != null) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> m && m.get("name") != null) {
                            names.add(String.valueOf(m.get("name")).trim());
                        }
                    }
                }
                if (!names.isEmpty()) {
                    return List.copyOf(names);
                }
            } catch (Exception ex) {
                // 忽略，继续文本行提取
            }
        }
        // ③ 格式化文本行（编号/圆点列表）
        names.addAll(extractNamesFromFormattedLines(text, skipPrefixes));
        return List.copyOf(names);
    }

    /**
     * M8-7：从格式化文本中按行提取条目名。
     * 支持 "1. 条目名（分类·…）" / "- 09:00-12:00 条目名（分类）" 等编号/列表行形态；
     * 备注/说明等非目标行跳过。
     */
    default List<String> extractNamesFromFormattedLines(String text, java.util.List<String> skipPrefixes) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        ResponseLineParser parser = lineParser();
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !parser.supports(trimmed)) {
                continue;
            }
            for (String item : parser.extractNames(trimmed)) {
                String candidate = item == null ? "" : item.trim();
                if (candidate.isEmpty() || skipPrefixes.stream().anyMatch(candidate::startsWith)) {
                    continue;
                }
                names.add(candidate);
            }
        }
        return List.copyOf(names);
    }

    private static void collectNames(com.fasterxml.jackson.databind.JsonNode node,
                                     Set<String> names) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            var n = node.get("name");
            if (n != null && n.isTextual() && !n.asText().isBlank()) {
                names.add(n.asText().trim());
            }
            node.fields().forEachRemaining(e -> collectNames(e.getValue(), names));
        } else if (node.isArray()) {
            node.forEach(n -> collectNames(n, names));
        }
    }

    /** 提取文本中的 JSON 数组（首个 '[' 到最后一个 ']'；容忍代码围栏/散文前缀） */
    static String extractJsonArray(String text) {
        if (text == null) {
            return null;
        }
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    private static boolean matchedAny(Set<String> candidates, String outputName) {
        return matchedAny(candidates, outputName, java.util.List.of());
    }

    /** CK-C5：后缀表参数化重载（业务 checker 经 nameSuffixes() 传入）。 */
    private static boolean matchedAny(Set<String> candidates, String outputName,
                                      java.util.List<String> suffixes) {
        return candidates.stream().anyMatch(c -> matches(c, outputName, suffixes));
    }

    /** 双向 contains 或归一化后相等，任一命中即算匹配（二参=空后缀表兼容面）。 */
    static boolean matches(String candidate, String outputName) {
        return matches(candidate, outputName, java.util.List.of());
    }

    /** CK-C5：后缀表参数化重载（业务面=attractive checker nameSuffixes()）。 */
    static boolean matches(String candidate, String outputName, java.util.List<String> suffixes) {
        if (candidate == null || outputName == null) {
            return false;
        }
        String c = candidate.trim();
        String o = outputName.trim();
        if (c.isEmpty() || o.isEmpty()) {
            return false;
        }
        if (c.contains(o) || o.contains(c)) {
            return true;
        }
        return normalize(c, suffixes).equals(normalize(o, suffixes));
    }

    /** 去常见后缀（剩余长度 ≥2）；"示例实体博物院" → "示例实体"、"天坛公园" → "天坛" */
    public static String normalize(String name, java.util.List<String> suffixes) {
        String n = name == null ? "" : name.trim();
        for (String suffix : suffixes) {
            if (n.length() - suffix.length() >= 2 && n.endsWith(suffix)) {
                n = n.substring(0, n.length() - suffix.length()).trim();
            }
        }
        return n;
    }

    /**
     * 引用校验报告。
     *
     * @param checked false=未校验（候选为空/输出不可解析），rate 无意义
     */
    record GroundingReport(List<String> unmatchedNames, int total, int matched,
                           boolean checked) {
        public double rate() {
            return total == 0 ? 1.0 : (double) matched / total;
        }
    }

    /** M8-6：保留性观测报告（lost=原宿主条目中有、新输出中无的条目名） */
    record RetentionReport(List<String> lostNames, int total, int kept) {
        public double rate() {
            return total == 0 ? 1.0 : (double) kept / total;
        }
    }
}
