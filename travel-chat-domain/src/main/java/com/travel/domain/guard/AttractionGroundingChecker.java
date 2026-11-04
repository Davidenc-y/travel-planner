package com.travel.domain.guard;

import com.agentic.framework.workflow.support.GroundingChecker;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * M8-2：生成端确定性引用校验（Grounding Check）实现（BK-3b2 R17：自
 * agentic-framework-workflow 迁入，原逻辑逐字；契约见 {@link GroundingChecker}）。
 *
 * <p>strict-attraction 开关绑定业务侧（travel.rag.grounding.strict-attraction，
 * 缺省 true，回退 false=关闭标注）；check/checkText/checkRetention 走契约
 * default（无实例状态），本类仅 override annotate（开关感知的未命中标注）。</p>
 */
@Component
public class AttractionGroundingChecker implements GroundingChecker {

    /** BU-13② + CJ-D4：非景点行停用词——yml 单源 travel.rag.grounding.skip-prefixes
     *  （chat yml 载体注释"CJ-D4 明文清剿：单源在此"）；字段默认=迁移前 11 词（测试直 new
     *  零改动面），Spring 装配经 @Value setter 同值覆盖（明文清剿=常量 public static final 删）。 */
    private java.util.List<String> skipPrefixes = java.util.List.of(
            "备注", "说明", "推荐理由", "交通", "住宿建议", "住宿", "门票",
            "餐饮", "其他", "总费用", "人均");

    @Override
    public java.util.List<String> skipPrefixes() {
        return skipPrefixes;
    }

    /** CK-C5：后缀表承接（原框架 SUFFIXES 7 词迁入；yml 键 travel.rag.grounding.name-suffixes）。 */
    private java.util.List<String> nameSuffixes = java.util.List.of(
            "博物院", "博物馆", "风景区", "景区", "公园", "寺", "塔");

    @Override
    public java.util.List<String> nameSuffixes() {
        return nameSuffixes;
    }

    /** CK-C5：yml 单源注入面（缺键=启动失败 E-148 精神——chat yml 载体显式值）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.grounding.name-suffixes}")
    void setNameSuffixesConfig(java.util.List<String> configured) {
        this.nameSuffixes = configured;
    }

    /** CK-C5：业务话术承接（原框架常量 UNKNOW_SOURCE_MARK 迁入；ChatRoutingStep 计数口径同源）。 */
    static final String UNKNOW_SOURCE_MARK = "（非知识库来源，请核实）";

    @Override
    public String unknownSourceMark() {
        return UNKNOW_SOURCE_MARK;
    }

    /** CJ-D4：yml 单源注入面（comma-separated→List；缺键=启动失败 E-148 fail-fast 精神）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.grounding.skip-prefixes}")
    void setSkipPrefixesConfig(java.util.List<String> configured) {
        this.skipPrefixes = configured;
    }

    /** S-D1：strict-attraction 开关（方案 01 §S-D/D-2；默认 true，回退 false=关闭标注） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.grounding.strict-attraction:true}")
    private boolean strictAttraction;

    /**
     * S-D1：未命中标注——逐行扫描（复用行提取与 matches 归一化），行内景点名存在
     * 未命中候选集者行尾追加"（非知识库来源，请核实）"。跳过行（备注/交通/门票等）
     * 与已标注行不重复处理。strict-attraction=false 或候选空/文本空 → 原样返回。
     */
    @Override
    public String annotate(Set<String> candidateNames, String outputText) {
        if (!strictAttraction || candidateNames == null || candidateNames.isEmpty()
                || outputText == null || outputText.isBlank()) {
            return outputText;
        }
        // 换行字符以 (char)10 表达（与原 '\n' 字面量逐字节等价；规避生成层转义歧义）
        String newline = String.valueOf((char) 10);
        String[] lines = outputText.split(newline, -1);
        StringBuilder out = new StringBuilder(outputText.length() + 64);
        boolean changed = false;
        for (String line : lines) {
            String trimmed = line.strip();
            boolean skippable = trimmed.isEmpty()
                    || skipPrefixes.stream().anyMatch(trimmed::startsWith)
                    || trimmed.endsWith("：") || trimmed.endsWith(":");
            List<String> names = skippable ? List.of()
                    : GroundingChecker.extractAttractionNames(line, skipPrefixes);
            boolean hasUnmatched = names.stream().anyMatch(n -> !matchedAny(candidateNames, n));
            out.append(line);
            if (hasUnmatched && !line.contains(UNKNOW_SOURCE_MARK)) {
                out.append(UNKNOW_SOURCE_MARK);
                changed = true;
            }
            out.append(newline);
        }
        return changed ? out.substring(0, out.length() - 1) : outputText;
    }

    private static boolean matchedAny(Set<String> candidates, String outputName) {
        return candidates.stream().anyMatch(c -> GroundingChecker.matches(c, outputName));
    }
}
