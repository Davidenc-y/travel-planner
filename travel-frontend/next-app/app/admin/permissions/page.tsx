'use client';

import { useState } from 'react';
import { toast } from 'sonner';
import { adminRoleApi, adminUserApi, type AdminUserRow } from '@/lib/api/admin';
import { getErrorMessage } from '@/lib/api/http';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { useAuth } from '@/lib/auth-context';
import { invalidateSwr, useApiQuery } from '@/lib/use-api-query';
import { SimpleTable } from '@/components/ui/simple-table';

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
        {/* CX-D5b：手写表格收敛 SimpleTable（dense 族类名逐字等价） */}
        <SimpleTable
          testId="capability-matrix"
          emptyMessage="暂无能力声明"
          rows={capEntries}
          rowKey={(r) => r[0]}
          columns={[
            { key: 'key', header: '能力', render: ([key]) => key, className: 'font-mono text-xs' },
            { key: 'label', header: '说明', render: ([, cap]) => cap.label },
            { key: 'user', header: '普通用户', render: ([, cap]) => (cap.roles.includes('USER') ? 'Allowed' : '—') },
            { key: 'admin', header: '管理员', render: ([, cap]) => (cap.roles.includes('ADMIN') ? <span className="text-brand-500">Allowed</span> : '—') },
          ]}
        />
      </section>

      {/* 下半：管理员列表 + 回收 */}
      <section className="space-y-2">
        <h2 className="text-sm font-bold">管理员（{admins.data?.total ?? 0}）</h2>
        {/* CX-D5b：手写表格收敛 SimpleTable（dense 族） */}
        <SimpleTable
          testId="admin-list"
          emptyMessage="暂无管理员"
          rows={admins.data?.rows ?? []}
          rowKey={(r) => r.id}
          columns={[
            { key: 'username', header: '用户名' },
            { key: 'email', header: '邮箱', render: (r) => r.email ?? '—' },
            { key: 'status', header: '状态', render: (r) => (r.status === 1 ? '正常' : '已禁用') },
            { key: 'op', header: '操作', render: (r) => (
              <button
                type="button"
                disabled={busyId === r.id || r.id === meId}
                onClick={() => onRevoke(r)}
                className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
              >
                回收权限
              </button>
            ) },
          ]}
        />
        {admins.error ? (
          <p className="text-sm text-red-500">{admins.error}</p>
        ) : null}
      </section>
    </div>
  );
}
