package com.travel.knowledge.structquery;

import com.agentic.framework.structquery.nl.ValueNormalizer;
import com.travel.knowledge.rag.config.QueryUnderstandingProperties;
import org.springframework.stereotype.Component;

/**
 * CV-C8（op1）：attraction 值归一 SPI——city/district 经 query-understanding
 * city-aliases（别名→规范城）+city-suffixes（后缀剥离）归一；type 经 type-synonyms
 * 归一到 6 值（CULTURE/NATURE/FOOD/SHOPPING/FAMILY/LEISURE）；其余字段=恒等。
 * supports 面=attraction 实体三字段（其余实体/字段由翻译器恒等透传）。
 */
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
        // city/district：别名→规范名优先，后缀剥离次之
        String canonical = properties.cityAliasMap().get(trimmed);
        if (canonical != null && !canonical.isBlank()) {
            return canonical;
        }
        return stripSuffix(trimmed);
    }

    /** type 同义词归一（大小写不敏感；查不到=原样返回=validator 白名单面诚实拒绝）。 */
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
        return trimmed;
    }

    /** city-suffixes 后缀剥离（后缀单源=committed yml；空表=直构路径零剥离）。 */
    private String stripSuffix(String trimmed) {
        for (String suffix : properties.getCitySuffixes()) {
            if (suffix != null && !suffix.isBlank() && trimmed.endsWith(suffix)
                    && trimmed.length() > suffix.length()) {
                return trimmed.substring(0, trimmed.length() - suffix.length());
            }
        }
        return trimmed;
    }
}
