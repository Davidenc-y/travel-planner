package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardVariantFolder;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * CW-E5a/CX-F4b：拼音折叠器——映射数据读 live GuardProperties.pinyinTable
 * （ASCII 键 Map 合法载体；热更经 applySwitchesFrom 拷贝面生效）。表空=fold 原样。
 */
@Component
public class PinyinFolder implements GuardVariantFolder {

    private final GuardProperties properties;

    public PinyinFolder(GuardProperties properties) {
        this.properties = properties;
    }

    /** 拼音映射数据（人工录入后非空=启用；逐调用读 live=热更即时）。 */
    public boolean hasTable() {
        return properties.getPinyinTable() != null && !properties.getPinyinTable().isEmpty();
    }

    @Override
    public String name() {
        return "pinyin";
    }

    @Override
    public String fold(String lower) {
        Map<String, String> table = properties.getPinyinTable();
        if (table == null || table.isEmpty() || lower == null) {
            return lower;
        }
        String s = lower;
        for (var e : table.entrySet()) {
            s = s.replace(e.getKey(), e.getValue());
        }
        return s;
    }
}
