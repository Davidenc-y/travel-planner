package com.travel.common.exception;

/**
 * M3-6：统一错误码枚举（code + HTTP 状态 + 默认文案），消除魔法数字散落。
 * 业务码与 HTTP 状态语义对齐由 GlobalExceptionHandler 按配置启用。
 */
public enum ErrorCode {

    OK(200, 200, "success"),
    BAD_REQUEST(40001, 400, "请求参数错误"),
    PARAM_INVALID(40002, 400, "参数非法"),
    USERNAME_EXISTS(40003, 409, "用户名已存在"),
    /** M5-1：邮箱已被其他账号绑定 */
    EMAIL_EXISTS(40004, 409, "邮箱已被绑定"),
    /** M7：请求携带的模型未注册/未启用/不可选（入口快速失败，不静默回退） */
    MODEL_NOT_FOUND(40005, 400, "模型不存在或不可用"),
    /** M8-9h：模型额度不足（DashScope 403 Free quota exhausted 等） */
    MODEL_QUOTA_EXCEEDED(40303, 402, "模型额度不足，请切换其他模型，或在控制台充值/关闭“仅免费额度”后重试"),
    /** M10-2c：模型维度熔断 OPEN（连续失败后暂不可用，可稍后/切换模型） */
    MODEL_CIRCUIT_OPEN(40304, 503, "模型暂不可用，请稍后重试或切换其他模型"),
    /** CA-4a：内容安全拦截（毒性防线 deny 出码；40305 空闲段位亲验） */
    CONTENT_BLOCKED(40305, 403, "输入包含不安全内容，请调整后重试"),
    /** CS-C1：用户级轮次 token 配额超限（小时/日双窗；修订⑦=新码 429——40303=MODEL_QUOTA_EXCEEDED(402) 充值语义错配禁复用） */
    USAGE_LIMIT_EXCEEDED(40309, 429, "当前用户本时段 token 用量已达上限，请稍后再试"),
    UNAUTHORIZED(40101, 401, "用户未登录"),
    AUTH_TOKEN_INVALID(40102, 401, "refreshToken 无效或已过期"),
    AUTH_TOKEN_EXPIRED(40103, 401, "refreshToken 已失效，请重新登录"),
    RATE_LIMITED(40301, 429, "请求过于频繁"),
    /** S-A3/A-5（P1-②）：模型不可用/无权限（DashScope 403 且错误体无额度码——原 FORBIDDEN 通用文案零使用，按方案改造） */
    MODEL_UNAVAILABLE(40302, 403, "该模型当前不可用，请切换模型"),
    NOT_FOUND(40401, 404, "资源不存在"),
    NOT_FOUND_ITEM(40402, 404, "条目不存在"),
    SESSION_NOT_FOUND(40404, 404, "会话不存在"),
    SYSTEM_ERROR(50000, 500, "系统异常"),
    ITINERARY_ERROR(50001, 500, "行程生成失败"),
    RAG_ERROR(50002, 500, "检索失败"),
    EXTERNAL_API(50301, 503, "外部服务异常"),
    /** M3-22：画像乐观锁冲突重试耗尽（跨实例写冲突） */
    PROFILE_CONFLICT(40901, 409, "画像更新冲突，请稍后重试"),
    /** M4-4：会话已关闭（ARCHIVED）后发送消息 */
    SESSION_CLOSED(40902, 409, "会话已关闭"),
    /** M4-9：行程当前状态不支持继续生成（已 GENERATED） */
    ITINERARY_NOT_RESUMABLE(40903, 409, "行程当前状态不支持继续生成"),
    /** M4-3：同幂等键请求仍在处理中（客户端同键退避重试） */
    MESSAGE_PROCESSING(40904, 409, "消息处理中，请稍后重试"),
    /** M4-8：行程仍在生成中（同 clientRequestId 并发请求应等待或走 resume） */
    ITINERARY_PROCESSING(40905, 409, "行程正在生成中，请稍后重试或使用继续生成"),
    /** CF-C3（R1-1 40302 三用分叉）：幂等键已绑定其他会话（40906 在册轮次中断顺延，40907 全仓空闲实锚） */
    IDEMPOTENCY_SESSION_BOUND(40907, 409, "幂等键已绑定其他会话，请刷新会话后重试"),
    /** MM-8-fix（二次审批）：方法级开关未启用（如灰度动态写默认关闭）——ResponseStatusException
     *  不被 GlobalExceptionHandler 识别会吞成 50000，改走 BusinessException 通道后 HTTP 405 可达客户端 */
    METHOD_NOT_ALLOWED(40501, 405, "方法不被允许（功能开关未启用）"),

    /** ChatService 幂等键校验（CK-B3：40001→40006 同名换码，W-4 码位复用消解） */
    IDEMPOTENCY_KEY_REQUIRED(40006, 400, "幂等键不能为空"),
    /** ChatService 会话关闭冲突（CK-B3：40902→40914 同名换码；40902 仅 SESSION_CLOSED 本义） */
    SESSION_STATE_CONFLICT(40914, 409, "会话状态冲突，请稍后重试"),
    /** ChatService 会话归属拒绝（CK-B3：40302→40306 同名换码；40302 仅 MODEL_UNAVAILABLE 本义） */
    SESSION_ACCESS_DENIED(40306, 403, "无权访问该会话"),
    /** CK-B3（W-4 消解）：管理功能访问拒绝（Admin 控制器 40302 字面量收编） */
    ADMIN_FORBIDDEN(40307, 403, "无权访问管理功能"),
    /** CK-B3（W-4 消解）：注入防线阻断（ChatGuardStep 40302 字面量收编；40305 毒性不变） */
    GUARD_INJECTION_BLOCKED(40308, 403, "输入包含不安全指令，请调整后重试"),

    // ==================== BX-2b（R2-6）：行程手动编辑四码 ====================
    /** BX-2b：地点未在目的地城市解析到（未命中集合随消息返回） */
    ITINERARY_ATTR_UNRESOLVED(40909, 409, "行程中的地点无法在目的地城市解析"),
    /** BX-2b：同日行程时间重叠（confirmedOverlap=true 放行） */
    ITINERARY_TIME_OVERLAP(40910, 409, "同日行程时间重叠，请调整或确认保留"),
    /** BX-2b：行程时间超出景点开放时间（norm 优先单区间判定） */
    ITINERARY_TIME_OUT_OF_HOURS(40911, 409, "行程时间超出景点开放时间"),
    /** BX-2b：行程当前状态不支持手动编辑（仅 GENERATED/CONFIRMED 可编辑） */
    ITINERARY_NOT_EDITABLE(40912, 409, "行程当前状态不支持手动编辑"),
    /** BY-3a⑦：并发编辑冲突（期望版本条件更新未命中=他人已先保存，前端提示刷新重试） */
    ITINERARY_VERSION_CONFLICT(40913, 409, "行程已被并发修改，请刷新后重试");

    private final int code;
    private final int httpStatus;
    private final String message;

    ErrorCode(int code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }

    public static ErrorCode of(int code) {
        for (ErrorCode e : values()) {
            if (e.code == code) {
                return e;
            }
        }
        return SYSTEM_ERROR;
    }
}
