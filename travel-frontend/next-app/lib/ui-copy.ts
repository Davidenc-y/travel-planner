'use client';

/**
 * CY-E3 op b2：首页示例问句与占位符后端下发 hook——经 attractionApi.uiCopy() 读
 * planning /api/v1/meta/ui-copy（后端 travel.ui.copy 单源），失败回落缺省
 * （缺省=不含城市名的通用文案，与后端字段缺省同值语义）。
 *
 * 审计修复（2026-12-13）：请求改为模块级单飞——文案是全局不变的配置，原先每个挂载该 hook 的
 * 组件各发一次请求；现在首次挂载发起一次，成功后缓存供所有组件共用，失败不缓存（下次挂载再试）。
 */
import { useEffect, useState } from 'react';
import { attractionApi } from '@/lib/api/attraction';

export interface UiCopy {
  suggestedPrompts: string[];
  searchPlaceholder: string;
  destinationPlaceholder: string;
}

/** 缺省文案（不含城市名；与后端 UiCopyProperties 字段缺省同值）。 */
export const UI_COPY_DEFAULTS: UiCopy = {
  suggestedPrompts: [
    '帮我规划一次三日游，预算 3000 元',
    '来一次四日亲子游，喜欢海边',
    '两日文化景点游',
    '一日美食游',
  ],
  searchPlaceholder: '搜索景点',
  destinationPlaceholder: '如：目的地名称',
};

/** 后端响应 → 文案（示例问句缺失时整体回落缺省；两个占位符各自回落）。 */
export function normalizeUiCopy(data: unknown): UiCopy {
  const d = (data ?? {}) as Record<string, unknown>;
  const prompts = Array.isArray(d.suggestedPrompts) ? d.suggestedPrompts : [];
  const pick = (v: unknown, fallback: string) =>
    typeof v === 'string' && v ? v : fallback;
  return {
    suggestedPrompts:
      prompts.length > 0 ? (prompts as string[]) : UI_COPY_DEFAULTS.suggestedPrompts,
    searchPlaceholder: pick(d.searchPlaceholder, UI_COPY_DEFAULTS.searchPlaceholder),
    destinationPlaceholder: pick(d.destinationPlaceholder, UI_COPY_DEFAULTS.destinationPlaceholder),
  };
}

let cached: UiCopy | null = null;
let inflight: Promise<UiCopy> | null = null;

/** 读取文案（单飞）：成功缓存；失败（含请求层同步抛错或返回空值）回落缺省且不缓存。 */
export function loadUiCopy(): Promise<UiCopy> {
  if (cached) return Promise.resolve(cached);
  if (!inflight) {
    // 经 Promise.resolve().then(...) 调用请求层：同步抛错也变成拒绝，统一走下方回落，不会把挂载中的组件弄崩
    inflight = Promise.resolve()
      .then(() => attractionApi.uiCopy())
      .then((res) => {
        cached = normalizeUiCopy(res?.data?.data);
        return cached;
      })
      .catch(() => UI_COPY_DEFAULTS)
      .finally(() => {
        inflight = null;
      });
  }
  return inflight;
}

/** 仅测试用：清空模块级缓存。 */
export function resetUiCopyCacheForTest() {
  cached = null;
  inflight = null;
}

export function useUiCopy(): UiCopy {
  const [copy, setCopy] = useState<UiCopy>(cached ?? UI_COPY_DEFAULTS);

  useEffect(() => {
    let cancelled = false;
    loadUiCopy().then((next) => {
      if (!cancelled) setCopy(next);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  return copy;
}
