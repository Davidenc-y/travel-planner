/**
 * CM-C3：markdown 图片 src 域白名单纯函数（img 外泄双修①面）。
 *
 * <p>放行域：MinIO 图床（NEXT_PUBLIC_MINIO_ENDPOINT，镜像 image-url.ts 同源）、
 * data: 内联、相对路径（/ 开头）；其余（任意 https: 外链等）返回 null——调用方将
 * img 降级为纯链接文本（safeHref 同款判定形态，判定语义=域白名单而非协议白名单）。
 * 白名单域解析容忍路径后缀（endpoint 可配为带 bucket 前缀形态）。</p>
 */
const MINIO_ENDPOINT = process.env.NEXT_PUBLIC_MINIO_ENDPOINT || 'http://192.168.253.129:9000';

function minioHosts(): string[] {
  const hosts: string[] = [];
  try {
    const ep = new URL(MINIO_ENDPOINT);
    hosts.push(`${ep.protocol}//${ep.host}`);
  } catch {
    // endpoint 配置非法：跳过（无 MinIO 放行域）
  }
  return hosts;
}

export function safeImgSrc(src: string | undefined | null): string | null {
  if (!src) return null;
  const trimmed = src.trim();
  if (!trimmed) return null;
  // CW-S1：反斜杠先行归一为 /，拒绝 //host 与 /\host 协议相对逃逸面
  const normalized = trimmed.replace(/\\/g, '/');
  if (normalized.startsWith('//')) return null;
  // CR-B3：data: → 仅 data:image/ 前缀放行（data:text/html 等脚本载体面闭合）；
  // 相对路径（单 / 开头）放行不变
  if (/^data:image\//i.test(trimmed)) return trimmed;
  if (/^\/(?!\/)/.test(normalized)) return normalized;
  // 域白名单：MinIO 图床
  for (const host of minioHosts()) {
    if (trimmed.toLowerCase().startsWith(`${host.toLowerCase()}/`)) return trimmed;
  }
  return null;
}
