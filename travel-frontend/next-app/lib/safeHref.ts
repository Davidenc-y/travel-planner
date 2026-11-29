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
  return SAFE_HREF_PATTERN.test(trimmed) ? trimmed : null;
}

/** CV-F8（op2）：图片源策略——站内相对路径或 http(s)（拒绝 `//host` 协议相对面）。 */
export function safeImgSrc(src: string | undefined | null): string | null {
  if (!src) return null;
  const trimmed = src.trim();
  if (!trimmed) return null;
  if (trimmed.startsWith('//')) return null; // 协议相对=外链逃逸面
  if (/^https?:\/\//i.test(trimmed) || trimmed.startsWith('/')) return trimmed;
  return null;
}
