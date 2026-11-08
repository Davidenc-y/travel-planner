package com.agentic.framework.stream.service;

/**
 * M6：业务错误码 → HTTP 状态映射。
 *
 * <p>BO-3（E-92 协议族收敛）：business-vocab 依赖 ErrorCode 类依赖收口为中性 int 映射表
 * （E-86 静态表形态先例）——映射对逐项取自宿主错误码枚举声明（R1 消费点冻结：调用方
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

    /** CM-E1：业务错误码映射 SPI 装载（ServiceLoader 静态初始化一次；宿主
     *  travel-common 经 META-INF/services 登记 BusinessErrorCodeHttpMapper=三进程全可见）。
     *  fallback 与现行逐字节等价：null→400、全部 mapper 未登记→500（原 getOrDefault(code,500) 面；
     *  v1.2"按码段 4xxxx→400"已撤销——会改未登记 4xxxx 码的现行 500 行为）。 */
    private static final java.util.List<com.agentic.framework.stream.spi.ErrorCodeHttpMapper> MAPPERS;

    static {
        java.util.List<com.agentic.framework.stream.spi.ErrorCodeHttpMapper> loaded = new java.util.ArrayList<>();
        for (com.agentic.framework.stream.spi.ErrorCodeHttpMapper mapper : java.util.ServiceLoader
                .load(com.agentic.framework.stream.spi.ErrorCodeHttpMapper.class)) {
            loaded.add(mapper);
        }
        MAPPERS = java.util.List.copyOf(loaded);
    }

    public static int httpStatus(Integer code) {
        if (code == null) {
            return 400;
        }
        for (com.agentic.framework.stream.spi.ErrorCodeHttpMapper mapper : MAPPERS) {
            Integer status = mapper.httpStatus(code);
            if (status != null) {
                return status;
            }
        }
        return 500;
    }
}
