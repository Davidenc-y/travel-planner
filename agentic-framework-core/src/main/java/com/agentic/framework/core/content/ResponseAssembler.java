package com.agentic.framework.core.content;

import java.util.List;
import java.util.function.Supplier;

/**
 * 响应组装静态工具（BZ-1d，R2-3 组合委托形态）：顺序组装+缺失段跳过+全缺失 fallback+过滤钩子。
 *
 * <p>中立性：段定义/标题/兜底文案/内容管线一律调用方注入；本类只做编排。
 * 静态工具形态（宿主响应面为全静态类，无法 implements 实例 SPI——R2-3 实锚）。</p>
 */
public final class ResponseAssembler {

    private ResponseAssembler() {
    }

    /** 段定义：key=标识（业务自用）、title=展示标题（业务注入）、content=内容供给。 */
    public record Section(String key, String title, Supplier<String> content) {
    }

    /**
     * 顺序组装：内容 null/空白=缺失段跳过；filter 逐段应用（null=恒等，业务已自带过滤管线时
     * 可传 null）；过滤后空白亦跳过；输出=【title】+换行+内容，段间空行分隔；全缺失返回 fallback。
     */
    public static String assemble(List<Section> sections, SectionFilter filter, String fallback) {
        StringBuilder sb = new StringBuilder();
        for (Section section : sections) {
            String raw = section.content() == null ? null : section.content().get();
            String text = raw == null || raw.isBlank() ? null : raw;
            if (text == null) {
                continue;
            }
            String applied = filter == null ? text : filter.filter(text);
            if (applied == null || applied.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append("【").append(section.title()).append("】\n").append(applied);
        }
        return sb.length() > 0 ? sb.toString() : fallback;
    }
}
