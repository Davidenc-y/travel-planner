'use client';

// CW-D7：按钮级权限包裹（无权渲染 fallback 或 null）。
import type { ReactNode } from 'react';
import { usePermission } from '@/lib/use-permission';

export function Can({
  code,
  children,
  fallback = null,
}: {
  code: string;
  children: ReactNode;
  fallback?: ReactNode;
}) {
  const { can } = usePermission();
  return <>{can(code) ? children : fallback}</>;
}
