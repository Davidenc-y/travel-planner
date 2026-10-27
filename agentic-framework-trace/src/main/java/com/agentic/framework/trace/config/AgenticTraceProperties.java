package com.agentic.framework.trace.config;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 链路追踪配置属性（BI-5，前缀 {@code agentic.trace.*}——E-71 全覆盖铁律：新模块入
 * agentic-framework-* 守卫域，声明面必须在此）。
 *
 * <p>过渡期披露：现行运行时配置键仍为 {@code travel.trace.*}（TraceProperties，键零触碰
 * 红线；MysqlTraceStore/LogTraceStore @ConditionalOnProperty 消费）；本类 {@code enabled}
 * 为新部署声明面，消费接线随 BI-6 TraceStore SPI 收集点统一（BG 批 ttlJitterPercent /
 * BI-1 AgenticGatewayProperties 同形态判例）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.trace")
public class AgenticTraceProperties {

    /** 框架链路追踪总开关声明面（缺省 true=现状开；BI-6 SPI 收集点接线消费）。 */
    private boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** store 选择镜像（CE-E2③：缺省翻转为 log=与框架实现一致；业务 application-chat.yml 早已
     * 显式 store: mysql 优先生效=行为零变化——R7-1 勘误：R1-9"全域无显式配置"系 grep 同行
     * 过滤漏检缩进段键；运行装配接线随 BK-5 R19 store 拆分）。 */
    @Pattern(regexp = "mysql|log", message = "store 仅支持 mysql|log")
    private String store = "log";

    /** 缓冲区容量镜像（travel.trace.buffer-size 缺省 1024）。 */
    @Min(1)
    private int bufferSize = 1024;

    /** 刷新间隔毫秒镜像（travel.trace.flush-interval-ms 缺省 1000）。 */
    private long flushIntervalMs = 1000;

    /** 批大小镜像（travel.trace.batch-size 缺省 50）。 */
    private int batchSize = 50;

    public String getStore() {
        return store;
    }

    public void setStore(String store) {
        this.store = store;
    }

    public int getBufferSize() {
        return bufferSize;
    }

    public void setBufferSize(int bufferSize) {
        this.bufferSize = bufferSize;
    }

    public long getFlushIntervalMs() {
        return flushIntervalMs;
    }

    public void setFlushIntervalMs(long flushIntervalMs) {
        this.flushIntervalMs = flushIntervalMs;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }
}
