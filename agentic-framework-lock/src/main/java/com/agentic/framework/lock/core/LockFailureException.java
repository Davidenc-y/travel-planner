package com.agentic.framework.lock.core;

/**
 * BP-6（E-92 终清/R4）：框架自持锁获取失败协议异常——原两 Port 抛业务 common 的
 * LockAcquireException（extends BusinessException），框架→业务依赖链就此断除
 * （lock 模块 pom 的 travel-common 边随本类落地撤除）。
 *
 * <p>协议形态沿 BL-4：仅持 code（40901），用户文案由 GlobalExceptionHandler 分支
 * 外提承载，HTTP 响应逐字节等价（409 状态对齐分支+R.fail(40901,"操作频繁，请稍后重试")）。
 * 非 BusinessException 子类：全库四业务消费方零 catch 实锚（异常直达 handler 专属分支），
 * 继承面收窄无行为外溢。</p>
 */
public class LockFailureException extends RuntimeException {

    private final int code;

    /** 协议形态（仅 code）——message 恒 null 与原 LockAcquireException(40901) 对齐。 */
    public LockFailureException(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
