import type { R } from '@/types';
import { planningApi } from './http';

// ==================== Attractions ====================
export const attractionApi = {
  list: (city?: string, type?: string, page = 1, size = 10) =>
    planningApi.get<R<import('@/types').PageResult<import('@/types').Attraction>>>('/api/v1/attractions', { params: { city, type, page, size } }),
  /** M5-1：全部城市列表。CV-G4b：附带 suffixes 单源（原前端 CITY_SUFFIXES retired） */
  listCities: () =>
    planningApi.get<R<{ cities: string[]; suffixes: string[] }>>('/api/v1/attractions/cities'),
  /** CV-G4b：偏好选项后端下发单源（原前端 INTEREST/PARTY 选项码内表 retired） */
  preferenceOptions: () =>
    planningApi.get<R<{ interestWords: string[]; partyOptions: string[] }>>('/api/v1/meta/preference-options'),
  /** CV-G4b：景点类型标签后端下发单源（原前端 ATTRACTION_TYPE_LABELS retired） */
  attractionTypes: () =>
    planningApi.get<R<Record<string, string>>>('/api/v1/meta/attraction-types'),
  /** CY-E3 op b2：首页示例问句与占位符后端下发单源 */
  uiCopy: () =>
    planningApi.get<R<{ suggestedPrompts: string[]; searchPlaceholder: string; destinationPlaceholder: string }>>('/api/v1/meta/ui-copy'),
  getById: (id: number) =>
    planningApi.get<R<import('@/types').Attraction>>(`/api/v1/attractions/${id}`),
  search: (query: string, ragType = 'hybrid', topK = 10) =>
    planningApi.post<R<import('@/types').SearchResult[]>>('/api/v1/attractions/search', { query, ragType, topK }),
  /** BX-2a/3a：景点名联想（手动编辑地点选择；limit 后端收敛 1~20） */
  suggest: (params: { city: string; q: string; limit?: number }) =>
    planningApi.get<R<import('@/types').AttractionSuggest[]>>('/api/v1/attractions/suggest',
      { params: { city: params.city, q: params.q, limit: params.limit ?? 8 } }),
  /** CR-A4b/A5：景点名 lookup 轻通道（hover 懒取专用；禁走 search=每 hover 一次 embedding 检索太贵） */
  lookup: (params: { name: string; limit?: number }) =>
    planningApi.get<R<import('@/types').AttractionLookup[]>>('/api/v1/attractions/lookup',
      { params: { name: params.name, limit: params.limit ?? 3 } }),
};
