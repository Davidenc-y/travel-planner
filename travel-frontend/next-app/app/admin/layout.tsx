'use client';

import { ReactNode } from 'react';
import Link from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import { ArrowLeft, LogOut } from 'lucide-react';
import { cn } from '@/lib/utils';
import { visibleNav } from '@/lib/nav-config';
import { useAuth } from '@/lib/auth-context';
import { ThemeToggle } from '@/components/theme-toggle';
import { RequireAdmin } from '@/components/admin/require-admin';
import { TaskProvider } from '@/lib/task-store';
import { TaskPoller } from '@/components/admin/task-poller';
import { TaskToaster } from '@/components/admin/task-toaster';
import { usePermission } from '@/lib/use-permission';
import { useConfirm } from '@/components/ui/confirm-dialog';

/**
 * CV-D6a：管理壳（左侧栏=visibleNav(true) 管理项 + 顶部条用户菜单与"返回站点"；
 * 内容区包 RequireAdmin——页面级内联守卫退役由本壳承担）。
 */
export default function AdminLayout({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const { username, logout, mounted } = useAuth();
  const { can } = usePermission(); // CW-D7：注入权限判定（rbac 关=回退 isAdmin 旧行为）
  const confirm = useConfirm(); // CY-B6：登出前确认（与 client-layout 同写法）
  const adminItems = visibleNav(true, can).filter((i) => i.audience === 'admin');

  const handleLogout = async () => {
    // CY-B6：退出加确认（与 client-layout.tsx 同写法）
    if (!(await confirm({ title: '确定退出登录？', danger: true, confirmText: '退出' }))) return;
    logout();
    router.replace('/');
  };

  return (
    <TaskProvider>
      {/* CW-D5a：全局任务轮询与 toaster 挂管理壳（children 内 upsert 即入堆叠） */}
      <TaskPoller />
      <TaskToaster />
      <div className="min-h-screen flex" data-testid="admin-shell">
      <aside className="w-56 shrink-0 border-r border-line flex flex-col">
        <div className="h-16 flex items-center px-4 border-b border-line">
          <span className="text-sm font-bold">管理控制台</span>
        </div>
        <nav className="flex-1 px-2 py-3 space-y-1">
          {adminItems.map((item) => {
            const active = pathname === item.href || pathname.startsWith(item.href + '/');
            return (
              <Link
                key={item.href}
                href={item.href}
                className={cn(
                  'block px-3 py-2 rounded-lg text-sm font-medium transition-colors focus-ring',
                  active ? 'bg-brand-500 text-white' : 'text-ink-secondary hover:bg-surface-2'
                )}
              >
                {item.label}
              </Link>
            );
          })}
        </nav>
        <div className="px-2 py-3 border-t border-line">
          <Link
            href="/"
            className="flex items-center gap-2 px-3 py-2 rounded-lg text-sm text-ink-secondary hover:bg-surface-2 focus-ring"
          >
            <ArrowLeft className="h-4 w-4" />
            返回站点
          </Link>
        </div>
      </aside>
      <div className="flex-1 flex flex-col min-w-0">
        <header className="h-16 border-b border-line flex items-center justify-between px-6">
          <span className="text-sm text-ink-faint">管理员控制面</span>
          <div className="flex items-center gap-2">
            <span className="text-sm text-ink-secondary hidden sm:inline" data-testid="admin-user">
              {mounted ? username : ''}
            </span>
            <button
              onClick={handleLogout}
              className="p-2 rounded-lg hover:bg-surface-2 transition-colors focus-ring"
              aria-label="退出"
            >
              <LogOut className="h-5 w-5" />
            </button>
            <ThemeToggle />
          </div>
        </header>
        <main className="flex-1 overflow-auto p-6">
          <RequireAdmin>{children}</RequireAdmin>
        </main>
      </div>
      </div>
    </TaskProvider>
  );
}
