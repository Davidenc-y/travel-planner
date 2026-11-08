package com.agentic.framework.stream.spi;

/**
 * CM-E1：业务错误码→HTTP 状态映射 SPI（ServiceLoader 装载）。宿主经 META-INF/services 登记；
 * 框架 fallback 与现行逐字节等价：null→400、未登记→500（StreamErrorMapper 原 getOrDefault(code,500) 面）。
 * 无 Spring 耦合、无启动顺序依赖（静态初始化一次装载）。
 */
public interface ErrorCodeHttpMapper {

    /** @return 映射的 HTTP 状态；null=未登记（走框架 fallback）。 */
    Integer httpStatus(Integer code);
}
