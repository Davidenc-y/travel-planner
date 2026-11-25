import type { R } from '@/types';
import { consumeSseStream, type SseStreamHandlers } from '../sse';
import { PLANNING_BASE, planningApi, getAccessTokenMemory } from './http';

// ==================== Itinerary ====================
export const itineraryApi = {
  generate: (data: import('@/types').ItineraryGenerateRequest) =>
    planningApi.post<R<import('@/types').ItineraryResponse>>('/api/v1/itineraries/generate', data),
  /** M6-16：行程流式生成（SSE）——失败由调用方回退 JSON generate */
  generateStream: (
    data: import('@/types').ItineraryGenerateRequest,
    signal: AbortSignal,
    handlers: SseStreamHandlers,
  ) => {
    const headers: Record<string, string> = {};
    // CU-3（遗留 #36）：行程生成 SSE 不经 axios 拦截器，鉴权头须显式携带；改读内存单源
    // （原读 localStorage，CN-K6a 已退役，恒空→请求不带 Authorization）。
    const token = getAccessTokenMemory();
    if (token) headers.Authorization = `Bearer ${token}`;
    return consumeSseStream(
      `${PLANNING_BASE}/api/v1/itineraries/generate/stream`,
      { ...data },
      headers,
      signal,
      handlers,
    );
  },
  getById: (id: number) =>
    planningApi.get<R<import('@/types').ItineraryResponse>>(`/api/v1/itineraries/${id}`),
  /** M27（E7）/RK-18（E-12）：导出 .ics——二进制下载改经 planningApi（responseType:'blob'，
   * 复用拦截器令牌与统一错误处理，删除手拼 Bearer 与 PLANNING_BASE 裸拼） */
  exportIcs: async (id: number): Promise<Blob> => {
    const res = await planningApi.get(`/api/v1/itineraries/${id}/export.ics`, {
      responseType: 'blob',
    });
    return res.data as Blob;
  },
  list: (page = 1, size = 10) =>
    planningApi.get<R<import('@/types').PageResult<import('@/types').ItineraryResponse>>>('/api/v1/itineraries', { params: { page, size } }),
  delete: (id: number) =>
    planningApi.delete<R<void>>(`/api/v1/itineraries/${id}`),
  /** BX-2d/3a：行程手动编辑保存（校验+建版+缓存直失收敛在后端编辑服务） */
  editContent: (id: number, payload: import('@/types').ItineraryContentEditPayload) =>
    planningApi.put<R<import('@/types').ItineraryContentEditResult>>(
      `/api/v1/itineraries/${id}/content`, payload),
  /** M28-6：标题重命名（同值前端已拦截；后端幂等兜底） */
  renameItinerary: (id: number, title: string) =>
    planningApi.patch<R<string>>(`/api/v1/itineraries/${id}/title`, { title }),
  /** M28-13：用户显式修改偏好元数据（同行人/兴趣）→ 行程约束列持久化 */
  updateConstraints: (id: number, payload: { party?: string; interests?: string[] }) =>
    planningApi.patch<R<import('@/types').ItineraryResponse>>(
      `/api/v1/itineraries/${id}/constraints`, payload),
  /** M4-9：断点续跑（仅 FAILED/僵尸 GENERATING 可续；同步等待同 generate） */
  resume: (id: number) =>
    planningApi.post<R<import('@/types').ItineraryResponse>>(`/api/v1/itineraries/${id}/resume`),
  /** M11-1：历史版本列表/详情 */
  versions: (id: number) =>
    planningApi.get<R<Array<Record<string, unknown>>>>(`/api/v1/itineraries/${id}/versions`),
  version: (id: number, version: number) =>
    planningApi.get<R<Record<string, unknown>>>(`/api/v1/itineraries/${id}/versions/${version}`),
  /** M15-4：版本切换（选中版本即当前使用，不新增版本；保留旧接口别名） */
  activateVersion: (id: number, version: number) =>
    planningApi.post<R<{ itineraryId: number; version: number; activeVersion: number }>>(
      `/api/v1/itineraries/${id}/versions/${version}/switch`),
  rollbackVersion: (id: number, version: number) =>
    planningApi.post<R<{ itineraryId: number; version: number; activeVersion: number }>>(
      `/api/v1/itineraries/${id}/versions/${version}/rollback`),
  /** M12：行程地图真实路网/住宿锚点（后端代理高德，前端不直连第三方） */
  mapRoutes: (id: number) =>
    planningApi.get<R<import('@/types').MapRouteResponse>>(`/api/v1/itineraries/${id}/map-routes`),
};
