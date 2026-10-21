'use client';

import { httpErrorCode } from '@/lib/api';

/**
 * BX-3d：手动编辑保存错误分型（40909/40910/40911/40912 → 用户提示面）。
 * 分型供接入层（详情页/弹窗）决定 toast 文案与 40910 二次确认流。
 */
export interface EditSaveErrorInfo {
  kind: 'unresolved' | 'overlap' | 'hours' | 'state' | 'unknown';
  code?: number;
  message: string;
}

export function describeEditSaveError(err: unknown): EditSaveErrorInfo {
  const code = httpErrorCode(err);
  const fallback = err instanceof Error ? err.message : String(err);
  switch (code) {
    case 40909:
      return { kind: 'unresolved', code, message: '存在未在目的地解析到的地点，请在行内重选库内匹配的景点后保存' };
    case 40910:
      return { kind: 'overlap', code, message: '存在同日时间重叠，可确认保留后再次保存' };
    case 40911:
      return { kind: 'hours', code, message: '存在超出景点开放时间的安排，请调整时间' };
    case 40912:
      return { kind: 'state', code, message: '行程当前状态不支持编辑' };
    default:
      return { kind: 'unknown', code, message: `保存失败: ${fallback}` };
  }
}
