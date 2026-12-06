/**
 * CX-D7a：数字格式化单源——毫秒时长两份手写实现（reliability page/cards）收敛。
 * 语义取 page 版（入参 unknown、`Number(v ?? 0)` 兜底）；数值入参下两版逐字同值。
 */
export function fmtMs(v: unknown): string {
  const n = Number(v ?? 0);
  return n >= 1000 ? (n / 1000).toFixed(1) + 's' : Math.round(n) + 'ms';
}
