package com.travel.common.exception;

import com.agentic.framework.core.exception.AgenticCodedException;
import lombok.Getter;

/**
 * 业务异常基类
 *
 * <p>BP-6（E-92 终清）协议族同址定版：与 ControlFlowException 标记居 common=
 * GlobalExceptionHandler 唯一映射点（框架侧 stream preflight catch 面披露项
 * 已由 BR-1 终清——E-106 覆盖原定版依据，同址理据仅余 handler 映射面）。</p>
 *
 * <p>BR-1（R1 接口形态）：implements 框架 {@link AgenticCodedException}
 * （方向=业务实现框架 ✓，继承树零改动）；ChatStreamServiceImpl catch 面改
 * 接口后 stream→common 反向边删除，HTTP 响应零变更。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Getter
public class BusinessException extends RuntimeException implements AgenticCodedException {

    private static final long serialVersionUID = 1L;

    private final int code;

    /** CV-H7a③：枚举常量构造（单源收敛面——字面量构造退役通道）。 */
    public BusinessException(ErrorCode errorCode) {
        this(errorCode.getCode(), errorCode.getMessage());
    }

    /** CV-H7a③：枚举常量构造+自定义消息覆盖面（message 逐字保持原字面量语义）。 */
    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode.getCode(), message);
    }

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public BusinessException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}
