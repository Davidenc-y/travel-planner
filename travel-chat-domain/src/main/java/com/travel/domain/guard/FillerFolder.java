package com.travel.domain.guard;

import com.agentic.framework.core.content.GuardProperties;
import com.agentic.framework.core.content.GuardVariantFolder;
import org.springframework.stereotype.Component;

/** CW-E5a：填充符剥离折叠器（读 filler-chars 逐项去除；chat yml 既有键同源）。 */
@Component
public class FillerFolder implements GuardVariantFolder {

    private final GuardProperties properties;

    public FillerFolder(GuardProperties properties) {
        this.properties = properties;
    }

    @Override
    public String name() {
        return "filler";
    }

    @Override
    public String fold(String lower) {
        // filler-chars 面由 GTN 静态 FILLER_CHARS 承载（setFillerChars 注入）——本折叠器
        // 保留作显式链位（空实现恒等=填充剥离仍走 GTN 既有路径）。
        return lower;
    }
}
