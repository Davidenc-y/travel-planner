package com.agentic.framework.core.content;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 统一消毒端口（CB-2a/E-134）：所有原文直达 LLM 或持久化存储的输入面收敛到同一
 * 消毒（{@link PromptSanitizers} 纯函数单源）；patterns 由宿主业务装配侧注入
 * （词表值全业务持有=E-126，框架零词表）。
 *
 * <p>中立性：纯 POJO 零 Spring 注解（R5-2 判例——framework core 模块零
 * AutoConfiguration，@ConditionalOnMissingBean 在业务 @Bean 上下文行为不可预期；
 * 由业务侧 @Bean 注册）。never ADD：消毒只移除内容（结构性保证输出 ≤ 输入长度），
 * 禁围栏/禁分隔符/禁改原文格式。</p>
 */
public class ContentSanitizerPort implements ContentSanitizer { // CL-D2：SPI 接口面（可插拔；既有引用多态兼容零改动）

    /** CY-D5 op5：活词面（volatile：宿主热更后 sanitize 逐次读到新表）。刷新只经下方受保护方法，
     *  字段保持私有（审计修复：曾放宽为 protected——子类桥接并不需要直接碰字段）。 */
    private volatile List<Pattern> patterns;

    public ContentSanitizerPort(List<Pattern> patterns) {
        this.patterns = patterns == null ? List.of() : List.copyOf(patterns);
    }

    /** 消毒本体（removal-only never-ADD；空 pattern 集=仅控制字符丢弃）。 */
    public String sanitize(String raw) {
        return PromptSanitizers.sanitize(raw, patterns);
    }

    /** CY-D5 op5：活词面刷新（protected=宿主业务侧子类桥接面；next 空值防范式） */
    protected void refreshPatterns(List<Pattern> next) {
        this.patterns = next == null ? List.of() : List.copyOf(next);
    }

    /** CQ-E3：null 透传变体（raw==null 原样返回，非 null 走消毒本体——四调用点 raw-null
     *  分支折叠用；方案所称 default 方法落 Port 具体类=四站点全具体类型引用，接口面零触碰）。 */
    public String sanitizeNullable(String raw) {
        return raw == null ? raw : sanitize(raw);
    }
}
