package com.agentic.framework.core.content;

/**
 * 节段过滤器 SPI（BZ-1c）：对组装前的单段文本做过滤/降级变换。
 *
 * <p>中立性：default 恒等（不实现=原样放行）；正则/占位符/开关等语义全部属业务实现侧。</p>
 */
public interface SectionFilter {

    /**
     * @param section 节点输出原文（可能为 null）
     * @return 过滤后文本；未命中时原样返回
     */
    default String filter(String section) {
        return section;
    }
}
