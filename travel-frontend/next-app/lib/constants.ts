/**
 * B5（front_design 06 §6，F-25）：前端常量层。
 * 状态枚举与错误码集中定义（与后端 ErrorCode/状态机口径对齐）；
 * "改哪页收哪页"——本批先接入 chat/itinerary 两页已改动处，其余页面后续迭代迁移。
 */

/** 行程状态（t_itinerary.status；后端实际写入 GENERATED/GENERATING/FAILED 三态） */
export const ITINERARY_STATUS = {
  GENERATING: 'GENERATING',
  GENERATED: 'GENERATED',
  FAILED: 'FAILED',
} as const;

/** R2/A5：行程状态联合类型（由常量反向推导） */
export type ItineraryStatus = (typeof ITINERARY_STATUS)[keyof typeof ITINERARY_STATUS];

/** 聊天会话状态（t_chat_session.status；后端实际写入 ACTIVE/ARCHIVED 两态） */
export const SESSION_STATUS = {
  ACTIVE: 'ACTIVE',
  ARCHIVED: 'ARCHIVED',
} as const;

/** R2/A5：会话状态联合类型 */
export type SessionStatus = (typeof SESSION_STATUS)[keyof typeof SESSION_STATUS];

/** 高频业务错误码（struct/13 附录 B 口径） */
export const ERROR_CODE = {
  /** 模型未找到（前端已选模型被禁用/未注册） */
  MODEL_NOT_FOUND: 40005,
  /** 模型额度不足（DashScope 403 Free quota exhausted） */
  MODEL_QUOTA_EXCEEDED: 40303,
  /** M10-2c：模型维度熔断 OPEN（连续失败后暂不可用） */
  MODEL_CIRCUIT_OPEN: 40304,
  /** 未登录 */
  UNAUTHORIZED: 40101,
  /** 限流 */
  RATE_LIMITED: 40301,
  /** 模型不可用（对齐后端 ErrorCode.MODEL_UNAVAILABLE 403/40302，S-A3 语义拆分；U-6 键名漂移收口） */
  MODEL_UNAVAILABLE: 40302,
  /** 内容安全拦截（CA-4a 毒性防线 deny 出码，对齐后端 ErrorCode.CONTENT_BLOCKED） */
  CONTENT_BLOCKED: 40305,
  /** 消息处理中（同 clientMessageId 在途） */
  MESSAGE_PROCESSING: 40904,
  /** 行程生成中（同 clientRequestId） */
  ITINERARY_PROCESSING: 40905,
  /** CR-A7/E-183：单会话并发（CQ 判例实名化——单会话并发=40906 串行设计码） */
  SESSION_BUSY_CONCURRENT: 40906,
  /** 幂等键已绑定其他会话（CF-C3 分叉独立码；CK-B3 后 40302 语义唯一化） */
  IDEMPOTENCY_SESSION_BOUND: 40907,
  /** CK-B4（对齐后端 CK-B3 同名换码）：会话归属拒绝（原 40302 复用面消解） */
  SESSION_ACCESS_DENIED: 40306,
  /** CK-B4：管理功能访问拒绝（Admin 控制器收编码） */
  ADMIN_FORBIDDEN: 40307,
  /** CK-B4：注入防线阻断（ChatGuardStep 注入分支收编码；40305 毒性不变） */
  GUARD_INJECTION_BLOCKED: 40308,
  /** CS-C3（修订⑦配套）：用户级轮次 token 配额超限（40303 充值语义禁复用） */
  USAGE_LIMIT: 40309,
} as const;

// CS-C3：兜底原因粗归因文案（对齐后端 FallbackReason 枚举；粗粒度 only，禁日志细节）
export const FALLBACK_REASON_TEXT: Record<string, string> = {
  SAFETY_BLOCKED: '消息未通过安全检查，已被拦截',
  DATA_INCOMPLETE: '相关知识数据暂不完整，回答可能有限',
  PERMISSION_DENIED: '没有访问所需资源的权限',
  BUDGET_EXCEEDED: '当前用量已达上限，请稍后再试',
  MODEL_TIMEOUT: '模型响应超时，本次回答可能不完整',
  MODEL_UNAVAILABLE: '模型服务暂时不可用',
  RATE_LIMITED: '操作过于频繁，请稍后再试',
  INTERNAL: '服务内部错误，请稍后重试',
};

/** 景点类型标签（attractions 页与后端枚举对齐） */
export const ATTRACTION_TYPE_LABELS: Record<string, string> = {
  CULTURE: '文化',
  NATURE: '自然',
  FOOD: '美食',
  SHOPPING: '购物',
  FAMILY: '亲子',
  LEISURE: '休闲',
  HOTEL: '住宿', // CO-F4：双端语义对齐（后端 type-keywords 已有两型，前端现显示“其他”）
  TRANSPORT: '交通', // CO-F4：同上
};

/** 聊天流式 Markdown 渲染开关的 localStorage key（09 C-02 守卫三） */
export const STREAM_MARKDOWN_PREF_KEY = 'travel.chat.stream-markdown';

/** R3（02-11 §10.2-R4）：行程列表 GENERATING 轮询间隔（M6-54 语义：仅生成中轮询，完成即停） */
export const ITINERARY_POLL_INTERVAL_MS = 3000;

/** RK-18/E-11：分页可选页幅（itinerary 页现状 [8,10,20,50] 具名化） */
export const PAGE_SIZE_OPTIONS = [8, 10, 20, 50];

/** RK-18/E-11：分页组件默认页幅（paged-options 现状 [10,20,50] 具名化；与上者现状默认不同，按 03 两具名常量保留） */
export const DEFAULT_PAGE_SIZE_OPTIONS = [10, 20, 50];
