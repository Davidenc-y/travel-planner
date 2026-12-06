import type { R } from '@/types';
import { consumeSseStream, type SseStreamHandlers } from '../sse';
import { PLANNING_BASE, planningApi, getAccessTokenMemory } from './http';

/**
 * V-3d：流式基址单路径配置化（用户决策②无 fallback）——设 NEXT_PUBLIC_STREAM_BASE
 * 为网关地址（8083）启用 Reactive 流式；不设=直连 planning(8081) 开发态。
 * 网关不可达=显式报错（禁静默降级/禁 session 级回退 memory——P0⑭）。
 */
export const STREAM_BASE = process.env.NEXT_PUBLIC_STREAM_BASE || PLANNING_BASE;

/**
 * CV-H8a slice four: client degradation report (fire-and-forget; backend counts in memory only).
 */
export function reportClientEvent(body: { type: string; detail?: string }) {
  return planningApi.post<R<void>>('/api/v1/client-events', body);
}

// ==================== Chat ====================
export const chatApi = {
  createSession: (title?: string) =>
    planningApi.post<R<string>>('/api/v1/chat/sessions', { title }),
  listSessions: () =>
    planningApi.get<R<import('@/types').ChatSession[]>>('/api/v1/chat/sessions'),
  getHistory: (sessionId: string) =>
    planningApi.get<R<import('@/types').ChatMessage[]>>(`/api/v1/chat/sessions/${sessionId}/history`),
  /** M4-9：clientMessageId 为消息幂等键——超时/40904 退避重试须携带同键 */
  /** M7 Batch 3：model 可选——请求级模型（null=角色默认） */
  sendMessage: (sessionId: string, message: string, clientMessageId?: string, model?: string,
                anchoredItineraryIds?: number[], preferences?: Record<string, unknown>) =>
    planningApi.post<R<import('@/types').ChatResponse>>(`/api/v1/chat/sessions/${sessionId}/messages`, {
      message,
      clientMessageId,
      ...(model ? { model } : {}),
      ...(anchoredItineraryIds && anchoredItineraryIds.length > 0 ? { anchoredItineraryIds } : {}),
      ...(preferences && Object.keys(preferences).length > 0 ? { preferences } : {}),
    }),
  /** M4-9：显式关闭会话（归档+收口摘要；禁止 beforeunload 触发） */
  /** M28-15/CV-F4：系统提示消息落库（类型化模板：type+params；服务端渲染消毒） */
  appendSystemNote: (sessionId: string, type: string, params?: Record<string, string>) =>
    planningApi.post<R<void>>(`/api/v1/chat/sessions/${sessionId}/system-note`, { type, params }),
  closeSession: (sessionId: string) =>
    planningApi.post<R<{ archived: boolean; finalized: boolean }>>(`/api/v1/chat/sessions/${sessionId}/close`),
  /** M5-1：更新会话标题（双击编辑保存） */
  updateTitle: (sessionId: string, title: string) =>
    planningApi.put<R<void>>(`/api/v1/chat/sessions/${sessionId}/title`, { title }),
  /** M6-36：中断在途轮次（PENDING → FAILED + Redis 中断标记） */
  interruptTurn: (sessionId: string, clientMessageId: string) =>
    planningApi.post<R<void>>(`/api/v1/chat/sessions/${sessionId}/turns/${clientMessageId}/interrupt`),
  /** M6-36：清除断点（用户发新消息时调用；后端 prepareStream 另有双保险） */
  clearBreakpoint: (sessionId: string, clientMessageId: string) =>
    planningApi.delete<R<void>>(`/api/v1/chat/sessions/${sessionId}/turns/${clientMessageId}/breakpoint`),
  /** M6-42：查询轮次状态（刷新后校验本地中断记录是否仍可恢复重试） */
  getTurnStatus: (sessionId: string, clientMessageId: string) =>
    planningApi.get<R<import('@/types').TurnStatus>>(
      `/api/v1/chat/sessions/${sessionId}/turns/${clientMessageId}`),
  /** CP-A3（E-177 候选·取消确认式律）：停止确认式下发——interrupt await+失败重试（500ms×3
   *  指数退避）+ getTurnStatus 状态回查（INTERRUPTED/FAILED/COMPLETED=行终态确认；CV-direct #55：COMPLETED=停止晚于后端完成，同为终态）。全部未确认→
   *  confirmed:false（调用方 toast"停止未确认，行程可能继续生成"）。禁 fire-and-forget
   *  吞失败（F-1 判例：取消是唯一权威信号通道）。delayFn 可注入（测试零真实等待）。 */
  confirmStopTurn: async (
      sessionId: string, clientMessageId: string,
      delayFn: (ms: number) => Promise<void> = (ms) => new Promise((r) => setTimeout(r, ms)),
  ): Promise<StopConfirmOutcome> => {
    let status: string | null = null;
    // CX-B3（F-6）：interrupt 响应体携带终态——首轮 POST 后即读响应，读到终态直接返回不再重复 POST
    try {
      const resp = await chatApi.interruptTurn(sessionId, clientMessageId);
      const statusFromResponse = (resp?.data?.data as { status?: string } | undefined)?.status ?? null;
      if (statusFromResponse === 'INTERRUPTED' || statusFromResponse === 'FAILED' || statusFromResponse === 'COMPLETED') {
        return { confirmed: true, status: statusFromResponse };
      }
    } catch { /* 网络失败不放弃：回查兜底 */ }
    // 纯回查兜底：不再重复 POST，最多 2 轮
    for (let attempt = 0; attempt < 2; attempt++) {
      try {
        const resp = await chatApi.getTurnStatus(sessionId, clientMessageId);
        status = resp?.data?.data?.status ?? null; // axios 双层：AxiosResponse.data=R envelope，再 .data=TurnStatus
        if (status === 'INTERRUPTED' || status === 'FAILED' || status === 'COMPLETED') {
          return { confirmed: true, status };
        }
      } catch { /* 回查失败→继续 */ }
      if (attempt < 1) await delayFn(500 * Math.pow(2, attempt));
    }
    return { confirmed: false, status };
  },
  /** CP-A6（F-1 Fix6）：刷新/关页场景 sendBeacon interrupt（pagehide 非 bounce 由调用方
   *  判定；beacon 失败静默 best-effort=A1 写回终检兜底）。AA-2 prewrite 同款匿名面：
   *  body accessToken 自校验（sendBeacon 无法携带 Authorization 头）。 */
  interruptTurnBeacon: (sessionId: string, clientMessageId: string) => {
    if (typeof navigator === 'undefined' || typeof navigator.sendBeacon !== 'function') return;
    // CU-3（遗留 #36）：CN-K6a 起 accessToken 为内存单源（localStorage 键已退役）——原读
    // localStorage 恒空致刷新中断 beacon 静默不发；改读内存单源，恢复"刷新即中断"设计。
    const token = getAccessTokenMemory();
    if (!token) return;
    navigator.sendBeacon(
      `${PLANNING_BASE}/api/v1/chat/turns/interrupt-beacon`,
      new Blob(
        [JSON.stringify({ sessionId, clientMessageId, accessToken: token })],
        { type: 'application/json' },
      ),
    );
  },
  /** M6-47：查询会话最近可恢复中断轮次（浏览器刷新后恢复重试入口，不依赖本地 key） */
  getLatestInterruptedTurn: (sessionId: string) =>
    planningApi.get<R<import('@/types').LatestInterruptedTurn>>(
      `/api/v1/chat/sessions/${sessionId}/interrupted-turn`),
  /** AA-2（T4）：幂等预写——sendBeacon 无法携带自定义头（无 Authorization），网关前置
   *  JWT 过滤器必 401；planning 侧 WebConfig 匿名白名单 + body accessToken 自校验本就
   *  为 sendBeacon 设计（AW-2 改道 PLANNING_BASE，语义与后端设计对齐）。 */
  prewriteTurn: (sessionId: string, clientMessageId: string, message: string) => {
    if (typeof navigator === 'undefined' || typeof navigator.sendBeacon !== 'function') return;
    // CU-3（遗留 #36）：同 interruptTurnBeacon——改读内存单源（原读 localStorage 恒空）。
    const token = getAccessTokenMemory();
    if (!token) return;
    navigator.sendBeacon(
      `${PLANNING_BASE}/api/v1/chat/turns/prewrite`,
      new Blob(
        [JSON.stringify({ clientMessageId, sessionId, body: message, accessToken: token })],
        { type: 'application/json' },
      ),
    );
  },
  /** M6：流式发送（SSE）——POST /messages/stream，事件回调驱动思考气泡与流式文本。
   *  V-3d：SSE 基址=STREAM_BASE 单路径（网关 8083 或 planning 8081，无 fallback）。 */
  sendMessageStream: (
    sessionId: string,
    message: string,
    clientMessageId: string,
    signal: AbortSignal,
    handlers: SseStreamHandlers,
    lastEventId?: string,
    model?: string,
    anchoredItineraryIds?: number[],
    preferences?: Record<string, unknown>,
  ) => {
    const headers: Record<string, string> = {};
    // CU-3（遗留 #36）：SSE 走 fetch 不经 axios 拦截器，鉴权头须由此显式携带；原读 localStorage
    // （CN-K6a 已退役）恒空→流式请求不带 Authorization。改读内存单源。
    const token = getAccessTokenMemory();
    if (token) headers.Authorization = `Bearer ${token}`;
    // P1：断线续传——携带最近收到的事件 id（仅 COMPLETED 重放生效）
    if (lastEventId) headers['Last-Event-ID'] = lastEventId;

    const attempt = (base: string) =>
      consumeSseStream(
        `${base}/api/v1/chat/sessions/${sessionId}/messages/stream`,
        {
          message,
          clientMessageId,
          ...(model ? { model } : {}),
          ...(anchoredItineraryIds && anchoredItineraryIds.length > 0 ? { anchoredItineraryIds } : {}),
          ...(preferences && Object.keys(preferences).length > 0 ? { preferences } : {}),
        },
        headers,
        signal,
        handlers,
    );

    // AA-2（T4）：发送前置幂等预写（fire-and-forget，失败不影响主链路）
    chatApi.prewriteTurn(sessionId, clientMessageId, message);

    // V-3d：STREAM_BASE 单路径（网关或 planning，无 fallback=P0⑭）
    return attempt(STREAM_BASE);
  },
};

/** CP-A3：confirmStopTurn 返回契约（confirmed+终态 status；未确认 status 可为 null/PENDING） */
export interface StopConfirmOutcome {
  confirmed: boolean;
  status: string | null;
}

/**
 * CP-A3：确认后本地中断态对齐（纯函数）——FAILED/COMPLETED=行终态且 M6-42 口径"FAILED 不显示重试"
 * →清该会话"已中断"卡；INTERRUPTED（保留重试入口，M6-36 语义）与未确认（保留+toast）均原样。
 */
export function reconcileStopLocalState<V extends { clientMessageId: string; text: string }>(
    prev: Record<string, V>, sid: string, status: string | null, confirmed: boolean,
): Record<string, V> {
  if (!confirmed || (status !== 'FAILED' && status !== 'COMPLETED')) return prev;
  const next = { ...prev };
  delete next[sid];
  return next;
}
