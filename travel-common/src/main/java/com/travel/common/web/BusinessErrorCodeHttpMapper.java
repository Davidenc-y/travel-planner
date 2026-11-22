package com.travel.common.web;

import com.agentic.framework.stream.spi.ErrorCodeHttpMapper;

import java.util.Map;

/**
 * CM-E1：业务错误码→HTTP 状态映射业务实现（原 StreamErrorMapper 静态表 40+ 条逐条迁移；
 * ServiceLoader 经 META-INF/services 登记全进程可见）。映射对逐项取自 ErrorCode 枚举声明
 * （BO-3/E-92 收敛面承继）；未知码返回 null=框架 fallback 500；null 码由框架面 400 承载。
 */
public final class BusinessErrorCodeHttpMapper implements ErrorCodeHttpMapper {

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
            // CS-C1：40309 USAGE_LIMIT_EXCEEDED 登记（新 ErrorCode 同轮同步判例同款；用户级配额超限=429 同 RATE_LIMITED 40301 族）
            Map.entry(40309, 429),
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
            // CF-C3：40907 IDEMPOTENCY_SESSION_BOUND 登记（409 同族）
            Map.entry(40907, 409),
            // BX-2b（R2-6）：手动编辑四码（409 HTTP 语义同族）
            Map.entry(40909, 409),
            Map.entry(40910, 409),
            Map.entry(40911, 409),
            Map.entry(40912, 409),
            // BY-3a（R1-5）：40913 VERSION_CONFLICT 登记（409 同族）
            Map.entry(40913, 409),
            Map.entry(50000, 500),
            Map.entry(50001, 500),
            Map.entry(50002, 500),
            Map.entry(50301, 503));

    @Override
    public Integer httpStatus(Integer code) {
        if (code == null) {
            return null; // null 码=框架 fallback 400 面
        }
        return CODE_TO_HTTP.get(code); // 未登记=null=框架 fallback 500 面
    }
}
