package com.travel.common.web;

import com.agentic.framework.stream.spi.ErrorCodeHttpMapper;

import java.util.Map;

/**
 * CM-E1：业务错误码→HTTP 状态映射业务实现（原 StreamErrorMapper 静态表 40+ 条逐条迁移；
 * ServiceLoader 经 META-INF/services 登记全进程可见）。映射对逐项取自 ErrorCode 枚举声明
 * （BO-3/E-92 收敛面承继）；未知码返回 null=框架 fallback 500；null 码由框架面 400 承载。
 */
public final class BusinessErrorCodeHttpMapper implements ErrorCodeHttpMapper {

    /** CV-H7a②：映射由 ErrorCode 枚举派生（手抄 44 条退役——枚举每项自带 httpStatus；
     *  40906=TURN_INTERRUPTED 新册面经枚举通道获得 409；新码登记=枚举单点零 Mapper 涟漪）。 */
    private static final Map<Integer, Integer> CODE_TO_HTTP;

    static {
        Map<Integer, Integer> m = new java.util.HashMap<>();
        for (com.travel.common.exception.ErrorCode ec : com.travel.common.exception.ErrorCode.values()) {
            m.put(ec.getCode(), ec.getHttpStatus());
        }
        CODE_TO_HTTP = java.util.Collections.unmodifiableMap(m);
    }

    @Override
    public Integer httpStatus(Integer code) {
        if (code == null) {
            return null; // null 码=框架 fallback 400 面
        }
        return CODE_TO_HTTP.get(code); // 未登记=null=框架 fallback 500 面
    }
}
