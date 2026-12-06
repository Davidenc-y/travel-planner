'use client';

import { useCallback } from 'react';

import { MODEL_PREF_KEY } from '@/lib/storage-keys';
import { useStorageStore } from './use-storage-store';

/**
 * M7 Batch 3：用户模型偏好（localStorage 持久化，仿 next-themes 模式）。
 *
 * <p>'' = 智能默认（不传 model，走后端角色默认）；选择具体 key 后持久化，
 * 聊天页/规划页共用同一 key；清除偏好回退默认。SSR 安全：初始 ''，
 * mount 后从 localStorage 水合，避免 hydration 不一致。</p>
 */
export function useModelPreference() {
  // CX-D6b：挂载回读+写时持久化收编 useStorageStore（裸串形态：parse/stringify 恒等）
  const [model, setModel, removeModel] = useStorageStore<string>(MODEL_PREF_KEY, '', {
    parse: (raw) => raw,
    stringify: (v) => v,
  });

  const select = useCallback((key: string) => {
    // 清除走 remove（状态回 ''+同步删键，无空串残留）；选型走 set（写时持久化）
    if (key) setModel(key);
    else removeModel();
  }, [setModel, removeModel]);

  return { model, select };
}
