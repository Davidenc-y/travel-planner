import { useEffect, useState } from 'react';
import { attractionApi } from './api/attraction';
import type { R } from '@/types';

/**
 * CV-G4b：前端枚举后端下发单源（原码内 INTEREST/PARTY 选项、ATTRACTION_TYPE_LABELS、
 * CITY_SUFFIXES 全部 retired）——模块级缓存 + 失败可重试（下次调用重发）。
 * 快照 getter 为同步读取面；组件经 useMetaOptions() 触发装载与重渲染。
 */

let interestOptions: string[] = [];
let partyOptions: string[] = [];
let typeLabels: Record<string, string> = {};
let loaded = false;
let inflight: Promise<void> | null = null;

export async function ensureMetaOptions(): Promise<void> {
  if (loaded) return;
  if (!inflight) {
    inflight = (async () => {
      const [pref, types] = await Promise.all([
        attractionApi.preferenceOptions(),
        attractionApi.attractionTypes(),
      ]);
      interestOptions = pref.data.data?.interestWords ?? [];
      partyOptions = pref.data.data?.partyOptions ?? [];
      typeLabels = types.data.data ?? {};
      loaded = true;
    })().catch(() => {
      // 失败释放 inflight → 下次调用重试（空态语义；后端为校验权威）
      inflight = null;
    });
  }
  await inflight;
}

export function interestOptionsSnapshot(): string[] {
  return interestOptions;
}

export function partyOptionsSnapshot(): string[] {
  return partyOptions;
}

export function attractionTypeLabelsSnapshot(): Record<string, string> {
  return typeLabels;
}

/** CV-G4b：本地测试装填缝（__tests__ 专用；生产链路勿调）。 */
export function installMetaOptionsForTests(
  interests: string[],
  parties: string[],
  labels: Record<string, string>,
): void {
  interestOptions = interests;
  partyOptions = parties;
  typeLabels = labels;
  loaded = true;
}

/** React 面：挂载即拉取；装载完成（或失败终态）后触发一次重渲染。 */
export function useMetaOptions(): { ready: boolean } {
  const [ready, setReady] = useState(loaded);
  useEffect(() => {
    if (loaded) {
      setReady(true);
      return;
    }
    let alive = true;
    ensureMetaOptions().finally(() => {
      if (alive) setReady(true);
    });
    return () => {
      alive = false;
    };
  }, []);
  return { ready };
}
