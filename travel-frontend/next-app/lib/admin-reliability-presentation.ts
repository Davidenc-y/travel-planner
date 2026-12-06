/**
 * CX-D7a：可靠性看板展示文案单源（原 reliability/page.tsx 手写函数收敛）。
 */
export function apiLabel(api: string): string {
  return api === 'route' ? '路线规划' : api === 'geocode' ? '地理编码' : api;
}
