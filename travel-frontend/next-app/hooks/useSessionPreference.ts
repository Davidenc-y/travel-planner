'use client';

import { useCallback } from 'react';
import { isPreferenceEmpty, type PreferenceTags } from '@/lib/schemas';
import { useStorageStore } from './use-storage-store';
import { mergeTagsAtKey } from '@/lib/preference-merge';

/** M28-6：导出供跨页面（版本弹窗）直写偏好标签用（挂载时恢复即生效） */
import { SESSION_PREFS_KEY as PREFS_STORAGE_KEY } from '@/lib/storage-keys';

export { PREFS_STORAGE_KEY }; // CX-D6a：单源转 storage-keys（itinerary-pref-sync 导入面保持）
const STORAGE_KEY = PREFS_STORAGE_KEY;

/** 按会话隔离的偏好标签状态（M23c，E4）——localStorage 持久化（跨刷新保留）。 */
export function useSessionPreference(currentSessionId?: string | null) {
  // CX-D6b：挂载回读+写时持久化收编 useStorageStore（JSON Record 形态与原一致；
  // 存储满/损坏静默=hook 默认语义，状态仍在内存）
  const [prefs, setPrefs] = useStorageStore<Record<string, PreferenceTags>>(STORAGE_KEY, {});

  const update = useCallback((sid: string, tags: PreferenceTags) => {
    setPrefs((prev) => ({ ...prev, [sid]: tags }));
  }, [setPrefs]);

  const setTags = useCallback(
    (sid: string, tags: PreferenceTags) => {
      update(sid, isPreferenceEmpty(tags) ? {} : tags);
    },
    [update],
  );

  /**
   * M28-15：基于最新存储值的合并写入（供异步回调使用——闭包里的旧 tags 再展开
   * 会覆盖并发写入；patch 收到的是最新值）。
   */
  const mergeTags = useCallback(
    (sid: string, patch: (prev: PreferenceTags) => PreferenceTags) => {
      setPrefs((prev) => mergeTagsAtKey(prev, sid, patch));
    },
    [setPrefs],
  );

  const clear = useCallback(
    (sid: string) => {
      update(sid, {});
    },
    [update],
  );

  const tagsOf = useCallback(
    (sid?: string | null): PreferenceTags => (sid ? prefs[sid] ?? {} : {}),
    [prefs],
  );

  return { tagsOf, setTags, mergeTags, clear };
}
