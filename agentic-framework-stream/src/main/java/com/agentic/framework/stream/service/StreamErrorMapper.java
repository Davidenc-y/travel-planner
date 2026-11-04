package com.agentic.framework.stream.service;

import java.util.Map;

/**
 * M6：业务错误码 → HTTP 状态映射。
 *
 * <p>BO-3（E-92 协议族收敛）：business-vocab 依赖 ErrorCode 类依赖收口为中性 int 映射表
 * （E-86 静态表形态先例）——映射对逐项取自 ErrorCode 枚举声明（R1 消费点冻结：调用方
 * =ChatStreamServiceImpl/StreamResponseSupport[planning]/AttractionController[knowledge]
 * 三处，签名 {@code httpStatus(Integer)->int} 零变更）；未知码回落 500=原 of() 的
 * SYSTEM_ERROR 回落语义，null→400 原语义保留。逐码等价由测试树对照 ErrorCode 全枚举断言。
 * 40906（轮次中断）不在 ErrorCode 枚举内，经本表同样回落 500——与改造前行为逐字节一致
 * （GlobalExceptionHandler 对 ControlFlowException/AgenticTurnInterruptSignal 家族的
 * 40906 收敛在 HTTP 层之上游——BR-1 后 TIE 挂框架信号族）。</p>
 */
public final class StreamErrorMapper {

    private StreamErrorMapper() {
    }

    /** 业务码→HTTP 状态（对齐 ErrorCode 枚举声明；键集=枚举 code 全集）。 */
    private static final Map<Integer, Integer> CODE_TO_HTTP = Map.ofEntries(
            Map.entry(200, 200),
            Map.entry(40001, 400),
            Map.entry(40006, 400),
            Map.entry(40306, 403),
            Map.entry(40307, 403),
            Map.entry(40308, 403),
            Map.entry(40914, 409),
            Map.entry(40002, 400),
            Map.entry(40003, 409),
            Map.entry(40004, 409),
            Map.entry(40005, 400),
            Map.entry(40303, 402),
            Map.entry(40304, 503),
            // CA-4a：40305 CONTENT_BLOCKED 登记（新 ErrorCode 同轮同步判例；403 同族）
            Map.entry(40305, 403),
            Map.entry(40101, 401),
            Map.entry(40102, 401),
            Map.entry(40103, 401),
            Map.entry(40301, 429),
            Map.entry(40302, 403),
            Map.entry(40401, 404),
            Map.entry(40402, 404),
            Map.entry(40404, 404),
            Map.entry(40501, 405),
            Map.entry(40901, 409),
            Map.entry(40902, 409),
            Map.entry(40903, 409),
            Map.entry(40904, 409),
            Map.entry(40905, 409),
            // CF-C3：40907 IDEMPOTENCY_SESSION_BOUND 登记（新 ErrorCode 同轮同步判例；409 同族）
            Map.entry(40907, 409),
            // BX-2b（R2-6）：手动编辑四码（等价测试驱动补齐——409 HTTP 语义同族）
            Map.entry(40909, 409),
            Map.entry(40910, 409),
            Map.entry(40911, 409),
            Map.entry(40912, 409),
            // BY-3a（R1-5）：40913 VERSION_CONFLICT 登记——R1-5 仅列 ErrorCode 侧，
            // BO-3 逐码等价守卫在闸门 A 拦截缺位，本条目为该登记的机械对应面（409 同族）
            Map.entry(40913, 409),
            Map.entry(50000, 500),
            Map.entry(50001, 500),
            Map.entry(50002, 500),
            Map.entry(50301, 503));

    public static int httpStatus(Integer code) {
        if (code == null) {
            return 400;
        }
        return CODE_TO_HTTP.getOrDefault(code, 500);
    }
}
