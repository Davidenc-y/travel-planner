package com.agentic.framework.stream.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架流式配置属性（BG-2，前缀 {@code agentic.stream.*}——E-71 全覆盖铁律）。
 *
 * <p>面向新部署的声明面，缺省值镜像既有 {@code 迁移期旧键族} 键域缺省
 * （BO-2b：legacy ChatStreamProperties 已删除，旧键经 NamespaceBridge 投影续命——
 * agentic.chat.stream.* 重写剥离 chat 段后由此类承接）。planningGraphStreamEnabled
 * 为业务侧开关不纳入框架声明面（R7 业务载体）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.stream")
public class AgenticStreamProperties {

    /** 框架流式装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticStream 同源消费）。 */
    private boolean enabled = true;

    /** SSE 响应超时毫秒（镜像 travel.chat.stream.timeout-ms 缺省 330000）。 */
    @Min(1)
    private long timeoutMs = 330_000;

    /** keepalive 推送间隔毫秒（镜像 travel.chat.stream.keepalive-ms 缺省 15000）。 */
    private long keepaliveMs = 15_000;

    /** 分块最大字符数（镜像 travel.chat.stream.chunk-max-chars 缺省 16）。 */
    @Min(1)
    private int chunkMaxChars = 16;

    /** BW-10⑩ + CJ-C3：ping 帧业务域——默认空串（框架默认不携带业务字面量=中立残留
     *  三严格面之三收口；domain=StreamMeta 标注标签面非过滤谓词〔R3 判据实锚〕，空串无害）；
     *  宿主显式覆盖：travel 双面落键 chat yml+knowledge yml {@code agentic.stream.ping-domain: chat}
     *  （travel 行为字节等价；回滚=revert 框架默认）。 */
    private String pingDomain = "";

    /** BW-10⑩：SSE 重连提示（默认 3000=原硬编码） */
    private long reconnectTimeMs = 3000L;

    /** CV-A5：DELETE 断连取消守卫配置（嵌套=yml agentic.stream.delete-cancel.*；
     *  同文件 Cancellation 嵌套先例） */
    private final DeleteCancel deleteCancel = new DeleteCancel();

    public DeleteCancel getDeleteCancel() {
        return deleteCancel;
    }

    /** CV-A5 守卫开关载体：是否要求 X-Turn-Attempt 尝试身份（默认 true=迟到/陈旧取消
     *  200 空操作；置 false=回退旧行为） */
    public static class DeleteCancel {
        private boolean requiresAttempt = true;

        public boolean isRequiresAttempt() {
            return requiresAttempt;
        }

        public void setRequiresAttempt(boolean requiresAttempt) {
            this.requiresAttempt = requiresAttempt;
        }
    }

    public String getPingDomain() {
        return pingDomain;
    }

    public void setPingDomain(String pingDomain) {
        this.pingDomain = pingDomain;
    }

    public long getReconnectTimeMs() {
        return reconnectTimeMs;
    }

    public void setReconnectTimeMs(long reconnectTimeMs) {
        this.reconnectTimeMs = reconnectTimeMs;
    }

    /** P-BJ1（BJ-5）：取消登记表 TTL 清扫声明面（键 agentic.stream.cancellation.*）。 */
    private final Cancellation cancellation = new Cancellation();

    /** BK-8：GET 续连通道开关（agentic.stream.get-channel.enabled，缺省 true；false 回 BJ 态 404）。 */
    private boolean getChannelEnabled = true;

    public boolean isGetChannelEnabled() {
        return getChannelEnabled;
    }

    public void setGetChannelEnabled(boolean getChannelEnabled) {
        this.getChannelEnabled = getChannelEnabled;
    }

    public Cancellation getCancellation() {
        return cancellation;
    }

    /** 两新键均有代码缺省值（提示词 §一 新键白名单）；ttl 设极大值=恢复无界旧行为。 */
    public static class Cancellation {

        /** 条目最大存活秒（缺省 600；键 agentic.stream.cancellation.ttl）。 */
        private long ttl = 600;

        /** 清扫周期秒（缺省 60；键 agentic.stream.cancellation.sweep-interval）。 */
        private long sweepInterval = 60;

        public long getTtl() {
            return ttl;
        }

        public void setTtl(long ttl) {
            this.ttl = ttl;
        }

        public long getSweepInterval() {
            return sweepInterval;
        }

        public void setSweepInterval(long sweepInterval) {
            this.sweepInterval = sweepInterval;
        }
    }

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

    public long getKeepaliveMs() {
        return keepaliveMs;
    }

    public void setKeepaliveMs(long keepaliveMs) {
        this.keepaliveMs = keepaliveMs;
    }

    public int getChunkMaxChars() {
        return chunkMaxChars;
    }

    public void setChunkMaxChars(int chunkMaxChars) {
        this.chunkMaxChars = chunkMaxChars;
    }
}
