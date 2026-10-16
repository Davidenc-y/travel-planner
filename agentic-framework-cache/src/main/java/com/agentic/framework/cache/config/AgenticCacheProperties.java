package com.agentic.framework.cache.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架缓存配置属性（BG-1，前缀 {@code agentic.cache.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署：外部项目引入依赖后以 {@code agentic.cache.*} 键获得类型安全+IDE 提示。
 * 既有部署 {@code travel.*} 旧键经 BG-5 兼容层（@Value 嵌套默认值双读）继续生效，零破坏（§六）。</p>
 *
 * <p>过渡期披露（§六 修订 P1）：本批 TtlJitter 操作常量维持 20% 硬编码不变（缺省值与之相等，
 * 行为零变化）；{@code ttlJitterPercent} 为声明面，消费接线随后续批统一，同一决策点不混用两种机制。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.cache")
public class AgenticCacheProperties {

    /** 框架缓存装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticCache 同源消费）。 */
    private boolean enabled = true;

    /**
     * TTL 抖动百分比（雪崩防护，TtlJitter 现行常量为 20%——本批仅声明面镜像，
     * 操作接线随后续批；缺省 20 与硬编码值相等保证语义一致。约束：[0,200]，
     * 以 Javadoc 声明——jakarta.validation-api 不在 starter 树内，零新依赖红线）。
     */
    @Min(0)
    @Max(100)
    private int ttlJitterPercent = 20;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getTtlJitterPercent() {
        return ttlJitterPercent;
    }

    public void setTtlJitterPercent(int ttlJitterPercent) {
        this.ttlJitterPercent = ttlJitterPercent;
    }
}
