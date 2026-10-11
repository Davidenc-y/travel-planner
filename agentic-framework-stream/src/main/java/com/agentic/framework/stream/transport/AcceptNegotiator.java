package com.agentic.framework.stream.transport;

/**
 * BJ-5：Accept 头协商纯函数（E-88 四原则之单端点协商）：
 * 含 text/event-stream→SSE（dual Accept→SSE 优先=现网等价）；仅 application/json→JSON；
 * 其他（缺失/空白/无关值）→SSE 缺省。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class AcceptNegotiator {

    public enum Mode { SSE, JSON }

    private AcceptNegotiator() {
    }

    public static Mode negotiate(String acceptHeader) {
        if (acceptHeader == null || acceptHeader.isBlank()) {
            return Mode.SSE;
        }
        boolean sse = false;
        boolean json = false;
        for (String part : acceptHeader.split(",")) {
            String media = part.strip().toLowerCase();
            if (media.contains("text/event-stream")) {
                sse = true;
            } else if (media.startsWith("application/json")) {
                json = true;
            }
        }
        if (sse) {
            return Mode.SSE;
        }
        if (json) {
            return Mode.JSON;
        }
        return Mode.SSE;
    }
}
