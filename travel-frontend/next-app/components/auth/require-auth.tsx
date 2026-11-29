'use client';

import { ReactNode, useEffect } from 'react';
import { useRouter } from 'next/navigation';
import { useAuth } from '@/lib/auth-context';

/**
 * CV-D6a：登录守卫（同 RequireAdmin 形态：加载骨架/未登录→login?from）。
 * 供后续把 chat/itinerary/profile 三处手写守卫收敛（本单元不迁那三处——
 * 避免扩大回归面，方案字面）。
 */
export function RequireAuth({ children, from }: { children: ReactNode; from?: string }) {
  const router = useRouter();
  const { isAuthenticated, mounted } = useAuth();

  useEffect(() => {
    if (!mounted) return;
    if (!isAuthenticated) {
      router.replace(`/login?from=${encodeURIComponent(from ?? '/')}`);
    }
  }, [mounted, isAuthenticated, router, from]);

  if (!mounted) {
    return (
      <div className="mx-auto max-w-6xl px-4 py-16" data-testid="auth-guard-loading">
        <div className="h-8 w-48 rounded-lg bg-surface-2 skeleton-shimmer" />
      </div>
    );
  }
  if (!isAuthenticated) {
    return null; // 跳转中
  }
  return <>{children}</>;
}
