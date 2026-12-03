'use client';

// CW-D7：权限判定 hook（rbac 关时 permissions 空 → 回退 isAdmin 旧行为）。
import { useAuth } from '@/lib/auth-context';

/** can(code) = isAdmin && (permissions 含 '*' 或含 code)；permissions 空=回退 isAdmin。 */
export function usePermission() {
  const { isAdmin, permissions } = useAuth();
  const perms = Array.isArray(permissions) ? permissions : [];
  const can = (code: string): boolean => {
    if (!isAdmin) return false;
    if (perms.length === 0) return true; // 回退：rbac 关=isAdmin 全权（旧行为）
    return perms.includes('*') || perms.includes(code);
  };
  return { can };
}
