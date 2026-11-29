// CV-D6a：导航配置单源（audience 三态 + capability 预留）——client-layout/middleware/
// admin 壳/首页能力卡统一读取；新增管理页自动受保护（PROTECTED_PREFIXES 前缀匹配）。
export type NavAudience = 'user' | 'admin' | 'any';

export interface NavItem {
  href: string;
  label: string;
  audience: NavAudience;
  capability?: string;
}

export const NAV_ITEMS: readonly NavItem[] = [
  { href: '/chat', label: '聊天', audience: 'user' },
  { href: '/itinerary', label: '行程', audience: 'user' },
  { href: '/attractions', label: '景点', audience: 'any' },
  { href: '/profile', label: '我的', audience: 'any' },
  { href: '/admin/attractions', label: '景点数据', audience: 'admin' },
  { href: '/admin/users', label: '用户管理', audience: 'admin' },
  { href: '/admin/permissions', label: '权限分配', audience: 'admin' },
  { href: '/admin/reliability', label: '可靠性看板', audience: 'admin' },
];

/** 管理员不再出现聊天/行程（audience user 面）；普通用户不可见 admin 面。 */
export function visibleNav(isAdmin: boolean): NavItem[] {
  return NAV_ITEMS.filter((i) => i.audience === 'any' || (i.audience === 'admin') === isAdmin);
}

export function isAdminPath(pathname: string): boolean {
  return pathname === '/admin' || pathname.startsWith('/admin/');
}

export const PROTECTED_PREFIXES = ['/chat', '/itinerary', '/profile', '/admin'] as const;

export function isProtectedPath(pathname: string): boolean {
  return PROTECTED_PREFIXES.some((p) => pathname === p || pathname.startsWith(p + '/'));
}
