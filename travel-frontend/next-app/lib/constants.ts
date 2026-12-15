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

/** 聊天会话状态（t_chat_session.status；后端实际写入 ACTIVE/ARCHIVED 两态） */
export const SESSION_STATUS = {
  ACTIVE: 'ACTIVE',
  ARCHIVED: 'ARCHIVED',
} as const;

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
  /** CY 事故修复（对齐后端 ErrorCode.MODEL_TURN_LIMIT_EXCEEDED）：单次请求用量上限（调用次数/token），已自动停止；不是额度不足 */
  MODEL_TURN_LIMIT_EXCEEDED: 40314,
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

/** CV-A7（#65）：JSON 回退可见性开关——true=回退成功后追加系统提示（UI 可见 +
 *  data-stream-path="json" DOM 标记供电池断言）；置 false=回退静默（旧形态） */
export const STREAM_FALLBACK_NOTICE_ENABLED = true;

// CV-G4b：ATTRACTION_TYPE_LABELS 码内标签表 retired——后端下发单源
// （GET /api/v1/meta/attraction-types；快照面 lib/meta-options.ts）

/** 聊天流式 Markdown 渲染开关的 localStorage key（09 C-02 守卫三） */
import { STREAM_MARKDOWN_PREF_KEY } from './storage-keys';

export { STREAM_MARKDOWN_PREF_KEY }; // CX-D6a：单源转 storage-keys

// CX-D7a：任务中心筛选下拉全列单源（原 admin/tasks 页手写）；CY 实弹 L8（2026-12-15）：补 BACKFILL
// （开放时间规范化补算任务已在任务中心出现，但筛选项里没有它——只能靠“全部类型”才看得到）
export const TASK_STATUSES = ['PENDING', 'RUNNING', 'SUCCESS', 'PARTIAL', 'FAILED'] as const;
export const TASK_TYPES = ['SINGLE', 'BATCH', 'SCAN', 'BACKFILL'] as const;

/** R3（02-11 §10.2-R4）：行程列表 GENERATING 轮询间隔（M6-54 语义：仅生成中轮询，完成即停） */
export const ITINERARY_POLL_INTERVAL_MS = 3000;

/** CX-D7a：轮询/刷新节拍单源（数值与原散写逐字一致；只换引用不改值） */
export const POLL_MS = {
  quotaBadge: 60_000,      // QuotaBadge 60s 兜底轮询（D2）
  sessionClock: 30_000,    // SessionList useNow 会话时钟
  adminList: 30_000,       // reliability 页 staleMs（RAG 质量/灰度/事件消费者/预算）
  modelList: 60_000,      // CY-B6：模型清单 staleMs（与 lib/api/model.ts 60 秒 TTL 对齐）
} as const;

/** CX-D7a：管理列表默认页幅（users/attractions 两页 size:20 散写收敛） */
export const DEFAULT_ADMIN_PAGE_SIZE = 20;

/** RK-18/E-11：分页可选页幅（itinerary 页现状 [8,10,20,50] 具名化） */
export const PAGE_SIZE_OPTIONS = [8, 10, 20, 50];

/** CY-B1：景点数据来源的中文文案（后端 source 码 → 展示文案；未知码兜底“知识库”）。 */
export const ATTRACTION_SOURCE_LABELS: Record<string, string> = {
  amap: '高德地图', manual: '人工录入', mock: '示例数据', web_enrich: '联网补充',
  es: '知识库', self_rag: '知识库', corrective_rag: '知识库', graph: '知识图谱', structquery: '知识库',
};
export function attractionSourceLabel(source?: string | null): string {
  if (!source) return '知识库';
  return ATTRACTION_SOURCE_LABELS[source] ?? '知识库';
}

/** CY-B1：景点类型徽标配色（未知码 → neutral）。 */
export const ATTRACTION_TYPE_TONE: Record<string, 'brand' | 'success' | 'warning' | 'danger' | 'neutral'> = {
  CULTURE: 'warning', NATURE: 'success', FOOD: 'danger', SHOPPING: 'brand',
  FAMILY: 'warning', LEISURE: 'neutral', HOTEL: 'brand', TRANSPORT: 'neutral',
};
export function attractionTypeTone(code?: string | null): 'brand' | 'success' | 'warning' | 'danger' | 'neutral' {
  return ATTRACTION_TYPE_TONE[code ?? ''] ?? 'neutral';
}

/** CY-B1：自由标签按文案字符码散列在四种浅色间轮换。 */
export function tagTone(tag: string): 'brand' | 'success' | 'warning' | 'danger' {
  return (['brand', 'success', 'warning', 'danger'] as const)[[...tag].reduce((a, c) => a + c.charCodeAt(0), 0) % 4];
}

/** RK-18/E-11：分页组件默认页幅（paged-options 现状 [10,20,50] 具名化；与上者现状默认不同，按 03 两具名常量保留） */
export const DEFAULT_PAGE_SIZE_OPTIONS = [10, 20, 50];
