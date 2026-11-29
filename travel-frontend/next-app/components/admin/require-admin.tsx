'use client';

import { ReactNode, useEffect } from 'react';
import { useRouter } from 'next/navigation';
import { useAuth } from '@/lib/auth-context';

/**
 * CV-D6a：管理员守卫（三态：加载骨架/未登录→login?from/非管理员→首页）。
 * 管理路由由 app/admin/layout.tsx 统一包裹（页面级内联守卫退役）。
 */
export function RequireAdmin({ children, from }: { children: ReactNode; from?: string }) {
  const router = useRouter();
  const { isAuthenticated, isAdmin, roleLoaded, mounted } = useAuth();

  useEffect(() => {
    if (!mounted) return;
    if (!isAuthenticated) {
      router.replace(`/login?from=${encodeURIComponent(from ?? '/')}`);
    } else if (roleLoaded && !isAdmin) {
      router.replace('/');
    }
  }, [mounted, isAuthenticated, isAdmin, roleLoaded, router, from]);

  // CV 审计修复（浏览器实弹）：isAdmin 初值 false、/users/me 异步返回——硬刷新/直达 /admin/* 时
  // 守卫在 mounted 后立刻把管理员当非管理员弹回首页。登录态下角色未返回前保持骨架，返回后才判定。
  if (!mounted || (isAuthenticated && !roleLoaded)) {
    return (
      <div className="mx-auto max-w-6xl px-4 py-16" data-testid="admin-guard-loading">
        <div className="h-8 w-48 rounded-lg bg-surface-2 skeleton-shimmer" />
      </div>
    );
  }
  if (!isAuthenticated || !isAdmin) {
    return null; // 跳转中空白（避免无权内容闪烁）
  }
  return <>{children}</>;
}
