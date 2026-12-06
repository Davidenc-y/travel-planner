import type { R } from '@/types';
import { planningApi } from './http';

// ==================== Models（M7 Batch 3 / CW-H6：模型清单 + 40005 缓存失效） ====================
let cachedModels: Promise<import('axios').AxiosResponse<R<import('@/types').ModelOption[]>>> | null = null;
let cachedAt = 0;

/** CX-D9：清单 TTL（60s）——原模块级 Promise 每 tab 生命周期冻结清单；超时自动重取 */
export const MODEL_LIST_TTL_MS = 60_000;

export const modelApi = {
  /** 前端可选模型清单（后端仅返回 enabled 且 selectable；embedding/rerank 不可选） */
  list: () => {
    if (!cachedModels || Date.now() - cachedAt >= MODEL_LIST_TTL_MS) {
      cachedModels = planningApi.get<R<import('@/types').ModelOption[]>>('/api/v1/models').catch((err) => {
        cachedModels = null;
        cachedAt = 0;
        return Promise.reject(err);
      });
      cachedAt = Date.now();
    }
    return cachedModels;
  },
  /** CW-H6：遇 40005 模型不可用时主动失效缓存，下次 list() 重新拉取 */
  invalidate: () => {
    cachedModels = null;
    cachedAt = 0;
  },
};
