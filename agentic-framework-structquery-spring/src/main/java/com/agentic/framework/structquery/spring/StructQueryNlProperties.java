package com.agentic.framework.structquery.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CV-C7（op3）：NL 层属性（agentic.structquery.nl.*；E-164 每键三件套面）。
 * mode=shadow|enforce——由 C9 业务侧消费（C9 另有 travel.structquery.nl.mode 总闸，
 * 两键面分工：本键=引擎装配形态，C9 键=意图接入形态，缺省 off）。
 */
@ConfigurationProperties(prefix = "agentic.structquery.nl")
public class StructQueryNlProperties {

    /** NL 引擎装配开关（默认 false=不装配；true=translator bean 面）。 */
    private boolean enabled = false;

    /** 生成器超时（默认 4000ms；超时 future.cancel(true) 面）。 */
    private long timeoutMs = 4000;

    /** 修复环轮数（默认 1；LlmSpecTranslator maxRepairRounds）。 */
    private int repairRounds = 1;

    /** 引擎形态（shadow|enforce；缺省 shadow=C9 消费面）。 */
    private String mode = "shadow";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getRepairRounds() {
        return repairRounds;
    }

    public void setRepairRounds(int repairRounds) {
        this.repairRounds = repairRounds;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }
}
