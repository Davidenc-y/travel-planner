'use client';

import { itineraryApi } from '@/lib/api/itinerary';
import { mergePreferenceSync } from '@/lib/schemas';
import { PREFS_STORAGE_KEY } from '@/hooks/useSessionPreference';

/**
 * BX-3d（R3-5）：锚定会话偏好 chip 同步——自 itinerary-version-dialog 提取的共享
 * 函数，版本弹窗与手动编辑保存两处调用。机制：经行程行自带 sessionId 定位
 * localStorage travel.chat.prefs 键，把行程最新约束（destination/days/budget/
 * startDate）合并进来源会话的偏好标签。失败静默（不阻断主流程）。
 */
export async function syncPreferenceToSession(iid: number): Promise<void> {
  try {
    const res = await itineraryApi.getById(iid);
    const d = res.data.data;
    if (!d?.sessionId) return;
    const firstDate = d.dayPlans?.[0]?.date ?? d.startDate;
    const raw = localStorage.getItem(PREFS_STORAGE_KEY);
    const all: Record<string, unknown> = raw ? JSON.parse(raw) : {};
    all[d.sessionId] = mergePreferenceSync(
      (all[d.sessionId] ?? {}) as Parameters<typeof mergePreferenceSync>[0],
      {
        destination: d.destination,
        days: d.days,
        budget: d.budget != null ? String(d.budget) : undefined,
        startDate: firstDate,
      },
    );
    localStorage.setItem(PREFS_STORAGE_KEY, JSON.stringify(all));
  } catch {
    // 偏好同步失败不影响版本切换/保存结果
  }
}
