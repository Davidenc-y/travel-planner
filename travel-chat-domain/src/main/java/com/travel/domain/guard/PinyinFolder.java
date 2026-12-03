package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardVariantFolder;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * CW-E5a：拼音折叠占位（映射数据由人工录入 §二十四，本拍不实现映射数据；
 * 表为空时 supports=false=不上链）。
 */
@Component
public class PinyinFolder implements GuardVariantFolder {

    /** 拼音映射数据（人工录入后非空=启用）。 */
    private volatile Map<String, String> pinyinTable = java.util.Map.of();

    public boolean hasTable() {
        return !pinyinTable.isEmpty();
    }

    /** 人工录入面（§二十四；执行器零数据）。 */
    public void setPinyinTable(Map<String, String> table) {
        this.pinyinTable = table == null ? java.util.Map.of() : java.util.Map.copyOf(table);
    }

    @Override
    public String name() {
        return "pinyin";
    }

    @Override
    public String fold(String lower) {
        if (pinyinTable.isEmpty() || lower == null) {
            return lower;
        }
        String s = lower;
        for (var e : pinyinTable.entrySet()) {
            s = s.replace(e.getKey(), e.getValue());
        }
        return s;
    }
}
