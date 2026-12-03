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
  { href: '/admin/attractions', label: '景点数据', audience: 'admin', capability: 'attraction:view' },
  { href: '/admin/users', label: '用户管理', audience: 'admin', capability: 'user:view' },
  { href: '/admin/permissions', label: '权限分配', audience: 'admin', capability: 'role:view' },
  { href: '/admin/reliability', label: '可靠性看板', audience: 'admin', capability: 'reliability:view' },
  // CW-D5b：任务中心（capability 字段 CW-D6/D7 消费）
  { href: '/admin/tasks', label: '任务中心', audience: 'admin', capability: 'task:view' },
];

/**
 * CW-D7：导航过滤升级——可注入权限判定（缺省回退 isAdmin 旧行为）。
 * capability 缺省项只按 audience 过滤；有 capability 的 admin 项需判定通过。
 */
export function visibleNav(isAdmin: boolean, can?: (code: string) => boolean): NavItem[] {
  return NAV_ITEMS.filter((i) => {
    if (i.audience === 'user') return !isAdmin;
    if (i.audience === 'admin') {
      if (!isAdmin) return false;
      if (i.capability && can) return can(i.capability);
      return true;
    }
    return true; // any
  });
}

export function isAdminPath(pathname: string): boolean {
  return pathname === '/admin' || pathname.startsWith('/admin/');
}

export const PROTECTED_PREFIXES = ['/chat', '/itinerary', '/profile', '/admin'] as const;

export function isProtectedPath(pathname: string): boolean {
  return PROTECTED_PREFIXES.some((p) => pathname === p || pathname.startsWith(p + '/'));
}
