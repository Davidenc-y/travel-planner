package com.travel.common.exception;

import lombok.Getter;

/**
 * 业务异常基类
 *
 * <p>BP-6（E-92 终清）协议族同址定版：与 ControlFlowException 标记居 common=
 * GlobalExceptionHandler 唯一映射点的结构理据（终端态标注，禁再触；框架侧
 * 唯一遗留消费 stream preflight 的 catch 面=台账在案披露项）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Getter
public class BusinessException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public BusinessException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}
