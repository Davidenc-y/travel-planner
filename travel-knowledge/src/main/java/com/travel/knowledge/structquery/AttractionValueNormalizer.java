package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.nl.ValueNormalizer;
import com.travel.common.geo.TypeTaxonomy;
import com.travel.knowledge.rag.config.QueryUnderstandingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * CV-C8（op1）：attraction 值归一 SPI——city/district 经 query-understanding
 * city-aliases（别名→规范城）+city-suffixes（后缀剥离）归一；type 经 type-synonyms
 * 归一到 6 值（CULTURE/NATURE/FOOD/SHOPPING/FAMILY/LEISURE）；其余字段=恒等。
 * supports 面=attraction 实体三字段（其余实体/字段由翻译器恒等透传）。
 */
@Slf4j
@Component
public class AttractionValueNormalizer implements ValueNormalizer {

    private static final java.util.Set<String> NORMALIZABLE_FIELDS =
            java.util.Set.of("city", "district", "type");

    private final QueryUnderstandingProperties properties;

    public AttractionValueNormalizer(QueryUnderstandingProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean supports(String entity, String field) {
        return "attraction".equals(entity) && NORMALIZABLE_FIELDS.contains(field);
    }

    @Override
    public Object normalize(String entity, String field, Object value) {
        if (!(value instanceof String s)) {
            return value;
        }
        String trimmed = s.trim();
        if ("type".equals(field)) {
            return normalizeType(trimmed);
        }
        // city/district：别名→规范名优先
        String canonical = properties.cityAliasMap().get(trimmed);
        if (canonical != null && !canonical.isBlank()) {
            return canonical;
        }
        // CV 审计修复（C9 实弹抓出）：区县列在库内**带后缀**存储（区/县/市/旗：西湖区、辛集市…），
        // 剥后缀=恒不命中 → district 不剥，原值透传。
        if ("district".equals(field)) {
            return trimmed;
        }
        // CV 审计修复（C9 实弹抓出）：city 后缀剥离首版无条件执行——后缀表含"州"（为"苏州市"→"苏州"
        // 而设），"苏州"→"苏"、"杭州"→"杭"→ SQL city='苏' 恒 0 行（库内 447 行城市名以"州"结尾）。
        // 现与 QueryUnderstandingServiceImpl.normalizeCity 同口径：已是清单规范名=直返；仅当剥离后
        // 命中城市清单才采用剥离值；否则原值透传（交 validator 诚实拒绝未知值）。
        if (cities().contains(trimmed)) {
            return trimmed;
        }
        String stripped = stripSuffix(trimmed);
        return cities().contains(stripped) ? stripped : trimmed;
    }

    /** 城市清单（配置绑定面；null 安全）。 */
    private java.util.Set<String> cities() {
        java.util.List<String> cities = properties.getCities();
        return cities == null ? java.util.Set.of() : new java.util.HashSet<>(cities);
    }

    /** type 同义词归一（大小写不敏感）：先查 type-synonyms，再查 type-keywords（分类关键词表，
     *  CV 审计修复：模型常直接返回类型的中文名"文化"/"历史"——它们只在 type-keywords 里）；
     *  两表都查不到=原样返回（库内 type 列为六值枚举，原值不会命中=需上层诚实处理）。 */
    private String normalizeType(String trimmed) {
        for (var e : properties.getTypeSynonyms().entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            for (String syn : e.getValue()) {
                if (syn != null && syn.trim().equalsIgnoreCase(trimmed)) {
                    return e.getKey();
                }
            }
        }
        java.util.Map<String, java.util.List<String>> keywords = properties.getTypeKeywords();
        if (keywords != null) {
            for (var e : keywords.entrySet()) {
                if (e.getValue() == null) {
                    continue;
                }
                for (String kw : e.getValue()) {
                    if (kw != null && kw.trim().equalsIgnoreCase(trimmed)) {
                        return e.getKey();
                    }
                }
            }
        }
        if (TypeTaxonomy.loadDefault().codes().contains(trimmed.toUpperCase())) {
            return trimmed.toUpperCase();
        }
        log.warn("[AttractionValueNormalizer] unmapped attraction type value: {}", trimmed);
        return trimmed;
    }

    /** CW-E2：后缀剥离单入口迁移 CityNames.suffixes()（GeoProperties 单源）。 */
    private String stripSuffix(String trimmed) {
        for (String suffix : com.travel.common.util.CityNames.suffixes()) {
            if (suffix != null && !suffix.isBlank() && trimmed.endsWith(suffix)
                    && trimmed.length() > suffix.length()) {
                return trimmed.substring(0, trimmed.length() - suffix.length());
            }
        }
        return trimmed;
    }
}
