/**
 * CY-B1：景点标签容错解析。库内 tags 多形态并存：JSON 数组字符串、分隔符文本、
 * 可能混入方括号/引号残片与英文类型码。
 */
export function parseAttractionTags(raw: string | null | undefined, typeLabels?: Record<string, string>): string[] {
  if (!raw || !raw.trim()) return [];
  const out: string[] = [];
  const push = (v: string) => {
    const cleaned = v.replace(/^[\s[\]【】"'“”‘’]+|[\s[\]【】"'“”‘’]+$/g, '').trim();
    if (!cleaned) return;
    if (/^[A-Z][A-Z_]+$/.test(cleaned)) {
      const label = typeLabels?.[cleaned];
      if (label) out.push(label);
      return;
    }
    if (!out.includes(cleaned)) out.push(cleaned);
  };
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) { parsed.forEach((p) => typeof p === 'string' && push(p)); return out; }
  } catch { /* 不是 JSON，按分隔符文本处理 */ }
  raw.split(/[,，;；、]/).forEach(push);
  return out;
}
