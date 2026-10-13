package com.agentic.framework.stream.core;

import java.util.Map;

/**
 * M6：跨域统一流式事件。
 *
 * <p>协议纪律：事件“只增、不改、不删”；data 由各域自定义，传输层统一 JSON 序列化。</p>
 *
 * <p>BP-3（R1 定版/E-104 豁免册）：{@code data} 字段保持 Object——record 内部异构载荷
 * （TOKEN=Map(text)/DONE=Map/null/ERROR=Map/PING=空 Map），API 面已由五个类型化工厂定界；
 * 全库构造点仅本文件（grep 实锚）。形状恢复统一走 {@link #dataAsMap()} 工厂契约访问器，
 * 消费方 instanceof 形状链与 @SuppressWarnings 清零（㊴：data 禁收窄）。</p>
 */
public record StreamEvent(
        int version,
        StreamEventType type,
        String stage,
        String message,
        Object data,
        StreamMeta meta,
        /** A-P2：可选的确定性事件 id（重放流=分块下标；普通流由传输适配器自增生成） */
        String eventId) {

    public static final int VERSION = 1;

    /**
     * BP-3 R1：工厂契约访问器——TOKEN/DONE/ERROR 工厂恒以 Map 构造 data（键恒 String），
     * THINKING=null/PING=空 Map。返回 {@code Map<String, Object>} 视图；data 非 Map 或
     * null 时返回 null。唯一契约强转与五个工厂同址（record 自证域）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dataAsMap() {
        return data instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    public static StreamEvent thinking(StreamMeta meta, String stage, String message) {
        return new StreamEvent(VERSION, StreamEventType.THINKING, stage, message, null, meta, null);
    }

    public static StreamEvent token(StreamMeta meta, String text) {
        return token(meta, text, null);
    }

    public static StreamEvent token(StreamMeta meta, String text, String eventId) {
        return new StreamEvent(VERSION, StreamEventType.TOKEN, null, null,
                Map.of("text", text == null ? "" : text), meta, eventId);
    }

    public static StreamEvent done(StreamMeta meta, Map<String, Object> data) {
        return done(meta, data, null);
    }

    public static StreamEvent done(StreamMeta meta, Map<String, Object> data, String eventId) {
        return new StreamEvent(VERSION, StreamEventType.DONE, null, null, data, meta, eventId);
    }

    public static StreamEvent error(StreamMeta meta, int code, String message) {
        return new StreamEvent(VERSION, StreamEventType.ERROR, null, message,
                Map.of("code", code, "message", message == null ? "" : message), meta, null);
    }

    public static StreamEvent ping(StreamMeta meta) {
        return new StreamEvent(VERSION, StreamEventType.PING, null, null, Map.of(), meta, null);
    }
}
