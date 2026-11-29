package com.agentic.framework.memory.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架记忆配置属性（BG-4b，前缀 {@code agentic.memory.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有业务键（迁移期旧键已退役，现单读 `agentic.*`）
 * （ShortTermMemoryProperties，旧类保留不删——红线⑬ 精神）。title/session/idempotency
 * 三附属前缀与旧键族（@Value 直读）不纳入本声明面。既有部署
 * 旧键经 NamespaceBridge 重写投影继续生效（BG-5 兼容层 @Value 双读已废止，CT-A4 对齐单读终态；§六披露）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.memory")
public class AgenticMemoryProperties {

    /** 框架记忆装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticMemory 同源消费）。 */
    private boolean enabled = true;

    /** 短期记忆开关镜像（travel.memory.shortterm.enabled 缺省 true）。 */
    private boolean shorttermEnabled = true;

    /** 窗口轮数镜像（travel.memory.shortterm.max-turns 缺省 10）。 */
    @Min(1)
    private int maxTurns = 10;

    /** 历史最大 token 镜像（travel.memory.shortterm.history-max-tokens 缺省 2000）。 */
    @Min(1)
    private int historyMaxTokens = 2000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isShorttermEnabled() {
        return shorttermEnabled;
    }

    public void setShorttermEnabled(boolean shorttermEnabled) {
        this.shorttermEnabled = shorttermEnabled;
    }

    public int getMaxTurns() {
        return maxTurns;
    }

    public void setMaxTurns(int maxTurns) {
        this.maxTurns = maxTurns;
    }

    public int getHistoryMaxTokens() {
        return historyMaxTokens;
    }

    public void setHistoryMaxTokens(int historyMaxTokens) {
        this.historyMaxTokens = historyMaxTokens;
    }
}
