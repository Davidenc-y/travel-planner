import type { R } from '@/types';
import { planningApi } from './http';

// ==================== Admin（M11-3：可靠性看板） ====================
export const adminApi = {
  /** 近 N 天可靠性聚合（后端按 travel.admin.user-ids 白名单门控） */
  reliabilityStats: (days = 7) =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/stats', {
      params: { days },
    }),
  /** E-5a：数据质量聚合（outbox 未消费/writeback PEL/对账标记） */
  dataQuality: () =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/data-quality'),
  /** E-5b：慢轮次聚合（按模型 P50/P95/avg/count + Top 慢轮次） */
  turnLatency: (days = 7) =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/turn-latency', {
      params: { days },
    }),
  /** S-B8：latency-spans 聚合（ttft/routing 分布/hedge 胜率/检索五段 P95；§八⑤授权端点） */
  latencySpans: (days = 7) =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/latency-spans', {
      params: { days },
    }),
  /** RK-13/D-5：RAG 线上质量（近 7 日 abstain/lowconf/degraded/hallucflag 日计数+合计） */
  ragQuality: () =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/rag-quality'),
  /** MM-6：灰度开关快照（全部已知键 → 当前布尔值；只读） */
  graySnapshot: () =>
    planningApi.get<R<Record<string, boolean>>>('/api/v1/admin/reliability/gray-release/snapshot'),
  /** MM-8：灰度动态切换（默认 40501=动态写未启用；成功返回新快照） */
  grayOverride: (key: string, on: boolean) =>
    planningApi.put<R<Record<string, boolean>>>(
      `/api/v1/admin/reliability/gray-release/${encodeURIComponent(key)}`,
      null,
      { params: { on } },
    ),
  /** AL-3：事件消费者注册中心观测（channel/key/grayKey/running/lastConsumeAt/计数） */
  eventConsumers: () =>
    planningApi.get<R<unknown[]>>('/api/v1/admin/reliability/event-consumers'),
  /** AY-2：LLM 预算水位（只读；日/小时已用+限额+degraded 标记） */
  budget: () =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/budget'),
  /** CX-C8：结构化查询 shadow 量具（只读；today=当日、week=近 7 日逐日求和的各 kind 视图） */
  structquery: () =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/reliability/structquery'),
};

// ==================== CV-D7a：管理用户 ====================
export interface AdminUserRow {
  id: number;
  username: string;
  /** 脱敏面（a***@domain） */
  email: string | null;
  role: string;
  status: number;
  createdAt: string;
}

export interface AdminUserPage {
  total: number;
  page: number;
  size: number;
  rows: AdminUserRow[];
}

export const adminUserApi = {
  /** CV-D3 分页列表（keyword=用户名/邮箱前缀；role/status 过滤；size 服务端钳 1..100） */
  list: (params: {
    keyword?: string;
    role?: string;
    status?: number;
    page?: number;
    size?: number;
  }) => planningApi.get<R<AdminUserPage>>('/api/v1/admin/users', { params }),
  /** 角色改派（守卫=40312 自操作/40311 最后活跃管理员——文案后端） */
  setRole: (id: number, role: string) =>
    planningApi.put<R<void>>(`/api/v1/admin/users/${id}/role`, { role }),
  /** 启用/禁用（禁用=token_version+1 旧令牌失效） */
  setStatus: (id: number, status: number) =>
    planningApi.put<R<void>>(`/api/v1/admin/users/${id}/status`, { status }),
  /** 重置密码（强度 8~64 字母+数字；成功后用户需重新登录） */
  resetPassword: (id: number, newPassword: string) =>
    planningApi.post<R<void>>(`/api/v1/admin/users/${id}/reset-password`, { newPassword }),
};

// ==================== CV-D7b：角色与能力矩阵 ====================
export interface RoleInfo {
  role: string;
  label: string;
  description: string;
}

export interface Capability {
  label: string;
  roles: string[];
}

export const adminRoleApi = {
  /** CV-D4：角色枚举与说明 */
  roles: () => planningApi.get<R<RoleInfo[]>>('/api/v1/admin/roles'),
  /** CV-D4：能力矩阵（key→{label,roles[]}；展示/前端过滤依据） */
  capabilities: () =>
    planningApi.get<R<Record<string, Capability>>>('/api/v1/admin/roles/capabilities'),
};

// ==================== CV-D8：景点数据管理（类型先声明，页面随 D8a/b 落地） ====================
export interface AdminAttractionRow {
  id: number;
  name: string;
  city: string;
  type: string;
  rating: number | null;
  indexed: number | null;
}

export const adminAttractionApi = {
  /** CV-D5 列表透传（keyword/indexed 筛选+分页钳位服务端） */
  list: (params: {
    city?: string;
    type?: string;
    keyword?: string;
    indexed?: number;
    page?: number;
    size?: number;
  }) => planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/attractions', { params }),
  /** CV-D5 详情 */
  detail: (id: number) => planningApi.get<R<Record<string, unknown>>>(`/api/v1/admin/attractions/${id}`),
  /** CV-D5 编辑（body=AttractionPatch 子集；X-Operator-Id 服务端填充） */
  update: (id: number, patch: Record<string, unknown>) =>
    planningApi.put<R<{ taskId: string }>>(`/api/v1/admin/attractions/${id}`, patch),
  /** CV-D5 重索引 */
  reindex: (id: number) => planningApi.post<R<{ taskId: string }>>(`/api/v1/admin/attractions/${id}/reindex`),
  /** CV-D5 任务进度 */
  task: (taskId: string) =>
    planningApi.get<R<Record<string, unknown>>>(`/api/v1/admin/attractions/tasks/${taskId}`),
  /** CV-D5 手动扫描 */
  scan: (limit?: number) =>
    planningApi.post<R<Record<string, unknown>>>('/api/v1/admin/attractions/scan', null, {
      params: { limit },
    }),
  /** CV-D5 三库一致性 */
  consistency: () =>
    planningApi.get<R<Record<string, unknown>>>('/api/v1/admin/attractions/consistency'),
};

/** CW-D5a：任务中心视图（camelCase；后端 AdminTaskController/EtlTaskView 对齐）。 */
export interface TaskView {
  taskId: string;
  taskType?: string;
  status?: string;
  total?: number;
  done?: number;
  failed?: number;
  error?: string;
  errorCode?: string;
  userMessage?: string;
  stage?: string;
  targetType?: string;
  targetId?: number;
  targetName?: string;
  operatorId?: number;
  createdAt?: string;
  updatedAt?: string;
  finishedAt?: string;
}

/** CW-D5a：任务中心 API（list/get/tasksByIds/retry；代理 planning /api/v1/admin/tasks）。 */
export const adminTaskApi = {
  list: (params: { status?: string; type?: string; page?: number; size?: number }) =>
    planningApi.get<R<{ total: number; page: number; size: number; rows: TaskView[] }>>(
      '/api/v1/admin/tasks',
      { params },
    ),
  get: (taskId: string) =>
    planningApi.get<R<TaskView>>(`/api/v1/admin/tasks/${encodeURIComponent(taskId)}`),
  tasksByIds: (ids: string[]) =>
    planningApi.post<R<{ total: number; page: number; size: number; rows: TaskView[] }>>(
      '/api/v1/admin/tasks/batch',
      { ids },
    ),
  retry: (taskId: string) =>
    planningApi.post<R<{ taskId: string }>>(`/api/v1/admin/tasks/${encodeURIComponent(taskId)}/retry`),
};
