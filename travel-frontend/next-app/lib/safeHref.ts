/**
 * FE-S1a/CV-F8（op2，#92）：链接策略收紧——站内相对路径（以单个 `/` 开头）+ `mailto:` +
 * `#` 三类放行；外部 http(s) 与 `//host` 协议相对地址一律返回 null（调用方降级纯文本）。
 * javascript:/data:/vbscript: 天然被拒（不以 `/` 单开头）。
 */
const SAFE_HREF_PATTERN = /^(?:\/(?!\/)|mailto:|#)/;

export function safeHref(href: string | undefined | null): string | null {
  if (!href) return null;
  const trimmed = href.trim();
  if (!trimmed) return null;
  // CW-S1 + 审计修复：反斜杠先行归一为 /，闭合 /\host 协议相对逃逸面并返回归一结果（防 \foo 原样透出）
  const normalized = trimmed.replace(/\\/g, '/');
  if (normalized.startsWith('//')) return null;
  return SAFE_HREF_PATTERN.test(normalized) ? normalized : null;
}

/** CW-S1：统一收敛至 lib/safeImgSrc.ts 单源实现，消除同名重复。 */
export { safeImgSrc } from './safeImgSrc';
