package com.agentic.framework.structquery.nl;

import java.util.List;

/**
 * CW-C6：组合值归一器——按 supports(entity, field) 顺序取首个匹配的 ValueNormalizer 执行，
 * 无匹配时恒等返回原值；解决多 ValueNormalizer bean 时单 bean ObjectProvider 冲突。
 */
public final class CompositeValueNormalizer implements ValueNormalizer {

    private final List<ValueNormalizer> delegates;

    public CompositeValueNormalizer(List<ValueNormalizer> delegates) {
        this.delegates = delegates == null ? List.of() : List.copyOf(delegates);
    }

    @Override
    public boolean supports(String entity, String field) {
        for (ValueNormalizer n : delegates) {
            if (n != null && n.supports(entity, field)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Object normalize(String entity, String field, Object value) {
        for (ValueNormalizer n : delegates) {
            if (n != null && n.supports(entity, field)) {
                return n.normalize(entity, field, value);
            }
        }
        return value;
    }
}
