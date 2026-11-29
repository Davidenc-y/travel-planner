package com.agentic.framework.stream.transport;

import com.agentic.framework.stream.config.AgenticStreamProperties;
import com.agentic.framework.stream.cancellation.registry.TurnCancellationRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;

import java.util.concurrent.ConcurrentMap;

/**
 * Streamable HTTP 附加动词通道（BK-8：GET 续连+DELETE 幂等终结——R23 三动词同挂
 * {@code agentic.stream.enabled}/{@code ConditionalOnAgenticStream} 既有闸面）。
 *
 * <p>GET 三态：get-channel 开关关=DISABLED（回 BJ 态 404）；Last-Event-ID（=clientMessageId）
 * 无在途=NO_IN_FLIGHT（204）；在途=IN_FLIGHT（200+状态告知流——chunker 确定性重放的
 * 诚实降级形态：现架构 SSE 直推无事件缓冲，重放内容=轮次状态合成事件+done；
 * 历史事件缓冲重放=超范围设计，留审计窗评审）。DELETE 两态：cancel 返回值即幂等终结
 * 结果（true=已终结/false=无在途，均 200 幂等语义披露）。</p>
 */
public class StreamableHttpChannel {

    /** GET 三态。 */
    public enum GetOutcome {
        /** get-channel 开关关（回 BJ 态，调用方 404） */
        DISABLED,
        /** 无在途轮（调用方 204） */
        NO_IN_FLIGHT,
        /** 在途轮（调用方 200+sseBody 状态告知流） */
        IN_FLIGHT
    }

    /** GET 状态流三元组（sseBody 供控制器直接以 text/event-stream 写回）。 */
    public record GetResult(GetOutcome outcome, String sseBody) {
        public static GetResult of(GetOutcome outcome) {
            return new GetResult(outcome, null);
        }
    }

    private final TurnCancellationRegistry registry;
    private final AgenticStreamProperties properties;

    public StreamableHttpChannel(TurnCancellationRegistry registry, AgenticStreamProperties properties) {
        this.registry = registry;
        this.properties = properties;
    }

    /** get-channel 开关（agentic.stream.get-channel.enabled，缺省 true——§一 白名单键族）。 */
    public boolean getChannelEnabled() {
        return properties.isGetChannelEnabled();
    }

    /**
     * GET 续连三态判定：开关→在途→状态告知流。
     *
     * @param lastEventId Last-Event-ID header（=clientMessageId，POST 流的事件键同源）
     */
    public GetResult get(String lastEventId) {
        if (!getChannelEnabled()) {
            return GetResult.of(GetOutcome.DISABLED);
        }
        if (lastEventId == null || lastEventId.isBlank() || registry.get(lastEventId) == null) {
            return GetResult.of(GetOutcome.NO_IN_FLIGHT);
        }
        return new GetResult(GetOutcome.IN_FLIGHT, inFlightBody(lastEventId));
    }

    /**
     * DELETE 幂等终结：取消在途轮（无在途=cancel 返回 false，仍 200 幂等语义披露）。
     * CV-A5：显式"当前轮"取消（op6 终检禁 registry.cancel 裸 cmid 形态）。
     */
    public boolean cancel(String clientMessageId) {
        return registry.cancelCurrent(clientMessageId);
    }

    /**
     * CV-A5（E-188）：按尝试引用取消——网关透传 X-Turn-Attempt 的定向取消通道
     * （迟到/陈旧 ref=无害 false）。
     */
    public boolean cancelByRef(String attemptRef) {
        return registry.cancelByRef(attemptRef);
    }

    /**
     * 在途状态告知流（SSE；status 事件+done 终态——确定性合成，无历史事件重放）。
     */
    private String inFlightBody(String clientMessageId) {
        // CE-D4③：clientMessageId JSON 转义（Jackson JsonStringEncoder——引号/反斜杠/换行
        // 不破坏帧结构、不注入伪事件；正常 id 无转义字符时输出逐字节等价）
        StringBuilder safe = new StringBuilder();
        com.fasterxml.jackson.core.io.JsonStringEncoder.getInstance()
                .quoteAsString(clientMessageId == null ? "" : clientMessageId, safe);
        return "event: status\ndata: {\"clientMessageId\":\"" + safe
                + "\",\"state\":\"in-flight\"}\n\n"
                + "event: done\ndata: [DONE]\n\n";
    }
}
