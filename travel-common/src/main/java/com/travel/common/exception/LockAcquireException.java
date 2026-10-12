package com.travel.common.exception;

/**
 * 锁获取失败异常（BK-6：框架 lock 端口自持协议异常——原直接抛 BusinessException(40901,"操作频繁，请稍后重试")，
 * 语义/码位逐字节不变；继承 BusinessException 保持既有 catch 兼容与响应映射。
 * 落位裁决（R15）：方案 §四.2 白名单明列 common GlobalExceptionHandler 映射分支=业务侧文件，
 * 依"实体所在即业务所在"豁免先例（E-92 根因注），本类居 common；fw lock 的 2 处 import
 * 作为闸门 A 披露豁免项（协议异常族，方案⑥条款优先于 E-92 字面）。）
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class LockAcquireException extends BusinessException {

    /** BL-4：协议形态（仅 code）——用户文案由 GlobalExceptionHandler 分支承载（外提）。 */
    public LockAcquireException(int code) {
        this(code, null);
    }

    public LockAcquireException(int code, String message) {
        super(code, message);
    }

    public LockAcquireException(int code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
