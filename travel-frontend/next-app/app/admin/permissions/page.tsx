'use client';

import { useState } from 'react';
import { toast } from 'sonner';
import { adminRoleApi, adminUserApi, type AdminUserRow } from '@/lib/api/admin';
import { getErrorMessage } from '@/lib/api/http';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { useAuth } from '@/lib/auth-context';
import { invalidateSwr, useApiQuery } from '@/lib/use-api-query';

/**
 * CV-D7b：权限分配页（上半=能力矩阵 能力×角色 Allowed；下半=管理员列表+回收按钮）。
 * 授权/回收=D3 role 端点（setRole）；错误统一 getErrorMessage（40311/40312 文案后端）；
 * 变更后 invalidateSwr('admin:users')。
 */
export default function AdminPermissionsPage() {
  const { userId: meId } = useAuth();
  const confirm = useConfirm();
  const [busyId, setBusyId] = useState<number | null>(null);

  const capabilities = useApiQuery(
    () => adminRoleApi.capabilities().then((res) => res.data.data),
    [],
    { cacheKey: 'admin:capabilities' }
  );
  const admins = useApiQuery(
    () =>
      adminUserApi
        .list({ role: 'ADMIN', page: 1, size: 100 })
        .then((res) => res.data.data),
    [],
    { cacheKey: 'admin:admin-list' }
  );

  const refresh = () => {
    // 变更后失效（复用 admin:users 前缀=用户列表与管理员列表双面重取）
    invalidateSwr('admin:users');
    admins.refetch();
  };

  const onRevoke = async (row: AdminUserRow) => {
    if (
      !(await confirm({
        title: `确认回收「${row.username}」的管理员权限？`,
        danger: true,
        confirmText: '回收',
      }))
    ) {
      return; // 取消=零请求
    }
    setBusyId(row.id);
    try {
      await adminUserApi.setRole(row.id, 'USER');
      refresh();
      toast.success('已回收管理员权限');
    } catch (err) {
      toast.error(getErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const capEntries = Object.entries(capabilities.data ?? {});

  return (
    <div className="space-y-8" data-testid="admin-permissions-page">
      {/* 上半：能力矩阵（能力 × 角色 Allowed） */}
      <section className="space-y-2">
        <h2 className="text-sm font-bold">能力矩阵</h2>
        <table className="w-full text-sm" data-testid="capability-matrix">
          <thead>
            <tr className="border-b border-line text-left text-ink-secondary">
              <th className="px-3 py-2 font-medium">能力</th>
              <th className="px-3 py-2 font-medium">说明</th>
              <th className="px-3 py-2 font-medium">普通用户</th>
              <th className="px-3 py-2 font-medium">管理员</th>
            </tr>
          </thead>
          <tbody>
            {capEntries.map(([key, cap]) => (
              <tr key={key} className="border-b border-line/60">
                <td className="px-3 py-2 font-mono text-xs">{key}</td>
                <td className="px-3 py-2">{cap.label}</td>
                <td className="px-3 py-2">{cap.roles.includes('USER') ? 'Allowed' : '—'}</td>
                <td className="px-3 py-2">
                  {cap.roles.includes('ADMIN') ? (
                    <span className="text-brand-500">Allowed</span>
                  ) : (
                    '—'
                  )}
                </td>
              </tr>
            ))}
            {capEntries.length === 0 ? (
              <tr>
                <td colSpan={4} className="px-3 py-4 text-center text-ink-faint">
                  暂无能力声明
                </td>
              </tr>
            ) : null}
          </tbody>
        </table>
      </section>

      {/* 下半：管理员列表 + 回收 */}
      <section className="space-y-2">
        <h2 className="text-sm font-bold">管理员（{admins.data?.total ?? 0}）</h2>
        <table className="w-full text-sm" data-testid="admin-list">
          <thead>
            <tr className="border-b border-line text-left text-ink-secondary">
              <th className="px-3 py-2 font-medium">用户名</th>
              <th className="px-3 py-2 font-medium">邮箱</th>
              <th className="px-3 py-2 font-medium">状态</th>
              <th className="px-3 py-2 font-medium">操作</th>
            </tr>
          </thead>
          <tbody>
            {(admins.data?.rows ?? []).map((row) => (
              <tr key={row.id} className="border-b border-line/60">
                <td className="px-3 py-2">{row.username}</td>
                <td className="px-3 py-2">{row.email ?? '—'}</td>
                <td className="px-3 py-2">{row.status === 1 ? '正常' : '已禁用'}</td>
                <td className="px-3 py-2">
                  <button
                    type="button"
                    disabled={busyId === row.id || row.id === meId}
                    onClick={() => onRevoke(row)}
                    className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
                  >
                    回收权限
                  </button>
                </td>
              </tr>
            ))}
            {(admins.data?.rows ?? []).length === 0 ? (
              <tr>
                <td colSpan={4} className="px-3 py-4 text-center text-ink-faint">
                  暂无管理员
                </td>
              </tr>
            ) : null}
          </tbody>
        </table>
        {admins.error ? (
          <p className="text-sm text-red-500">{admins.error}</p>
        ) : null}
      </section>
    </div>
  );
}
