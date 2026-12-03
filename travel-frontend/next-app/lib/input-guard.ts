/**
 * CW-E7：前端输入护栏——长度 + 垃圾重复 + 空白校验（纯函数，可独立单测）。
 *
 * 违禁词检测已统一收敛至后端 Guard 链（40305/40308），前端不再内置明文正则。
 */

export interface InputGuardResult {
  ok: boolean;
  reason?: string;
}

/**
 * 兼容旧签名：前端不再做违禁词正则匹配（由后端统一防护）。
 */
export function checkInput(_text: string): InputGuardResult {
  return { ok: true };
}

/**
 * 垃圾输入检测：检测任意 2 字符对连续重复出现 >threshold 次。
 * 典型场景："北京"重复 500 次的极限超长输入。
 */
export function isRepetitiveSpam(text: string, threshold = 20): boolean {
  if (text.length < 50) return false;
  const seen = new Map<string, number>();
  for (let i = 0; i < text.length - 1; i += 2) {
    const pair = text.slice(i, i + 2);
    const count = (seen.get(pair) || 0) + 1;
    seen.set(pair, count);
    if (count > threshold) return true;
  }
  return false;
}

/**
 * 输入长度验证：与后端 ChatController 200 字上限对齐。
 */
export function validateLength(text: string, max = 200): InputGuardResult {
  const trimmed = text.trim();
  if (!trimmed) {
    return { ok: false, reason: '请输入消息内容' };
  }
  if (trimmed.length > max) {
    return { ok: false, reason: `消息过长（${trimmed.length}字），请精简至${max}字以内` };
  }
  return { ok: true };
}

/**
 * 综合护栏：长度 + 垃圾重复校验。
 */
export function guardInput(text: string): InputGuardResult {
  const len = validateLength(text);
  if (!len.ok) return len;

  if (isRepetitiveSpam(text.trim())) {
    return { ok: false, reason: '检测到大量重复内容，请输入有意义的问题' };
  }

  return checkInput(text.trim());
}
