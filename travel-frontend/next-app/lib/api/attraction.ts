import type { R } from '@/types';
import { knowledgeApi } from './http';

// ==================== Attractions ====================
export const attractionApi = {
  list: (city?: string, type?: string, page = 1, size = 10) =>
    knowledgeApi.get<R<import('@/types').PageResult<import('@/types').Attraction>>>('/api/v1/attractions', { params: { city, type, page, size } }),
  /** M5-1：全部城市列表（“浏览全部”下拉动态数据源） */
  listCities: () =>
    knowledgeApi.get<R<string[]>>('/api/v1/attractions/cities'),
  getById: (id: number) =>
    knowledgeApi.get<R<import('@/types').Attraction>>(`/api/v1/attractions/${id}`),
  search: (query: string, ragType = 'hybrid', topK = 10) =>
    knowledgeApi.post<R<import('@/types').SearchResult[]>>('/api/v1/attractions/search', { query, ragType, topK }),
  /** BX-2a/3a：景点名联想（手动编辑地点选择；limit 后端收敛 1~20） */
  suggest: (params: { city: string; q: string; limit?: number }) =>
    knowledgeApi.get<R<import('@/types').AttractionSuggest[]>>('/api/v1/attractions/suggest',
      { params: { city: params.city, q: params.q, limit: params.limit ?? 8 } }),
  /** CR-A4b/A5：景点名 lookup 轻通道（hover 懒取专用；禁走 search=每 hover 一次 embedding 检索太贵） */
  lookup: (params: { name: string; limit?: number }) =>
    knowledgeApi.get<R<import('@/types').AttractionLookup[]>>('/api/v1/attractions/lookup',
      { params: { name: params.name, limit: params.limit ?? 3 } }),
};
