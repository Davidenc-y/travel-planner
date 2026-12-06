'use client';

import { useState } from 'react';
import { toast } from 'sonner';
import { adminUserApi, type AdminUserRow } from '@/lib/api/admin';
import { getErrorMessage } from '@/lib/api/http';
import { DataTable, type DataTableColumn } from '@/components/ui/data-table';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { useAuth } from '@/lib/auth-context';
import { invalidateSwr, useApiQuery } from '@/lib/use-api-query';
import { Can } from '@/components/admin/can';
import { useDebouncedValue } from '@/hooks/use-debounced-value';
import { Dialog } from '@/components/ui/dialog';
import { FilterBar } from '@/components/ui/filter-bar';
import { roleLabel, statusLabel } from '@/lib/admin-user-presentation';
import { DEFAULT_ADMIN_PAGE_SIZE } from '@/lib/constants';

/**
 * CV-D7a：用户管理页（DataTable+筛选+分页+行操作）。行操作均二次确认（useConfirm）；
 * 错误统一 getErrorMessage（40311/40312 文案来自后端）；变更后 invalidateSwr('admin:users')
 * 前缀失效=挂载实例重取（BY-3b⑦ 广播面）。重置密码=行内弹窗输入新密码（8~64 字母+数字）。
 */
export default function AdminUsersPage() {
  const { userId: meId } = useAuth();
  const confirm = useConfirm();
  // CX-D2：关键字 300ms 防抖（输入即时回显，查询按防抖值发起，筛选语义不变）
  const [keywordInput, setKeywordInput] = useState('');
  const keyword = useDebouncedValue(keywordInput, 300);
  const [role, setRole] = useState('');
  const [page, setPage] = useState(1);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [resetTarget, setResetTarget] = useState<AdminUserRow | null>(null);
  const [newPassword, setNewPassword] = useState('');

  const users = useApiQuery(
    () =>
      adminUserApi
        .list({ keyword: keyword || undefined, role: role || undefined, page, size: DEFAULT_ADMIN_PAGE_SIZE })
        .then((res) => res.data.data),
    [keyword, role, page],
    { cacheKey: `admin:users:${keyword}:${role}:${page}` }
  );

  const rows = users.data?.rows ?? [];
  const totalPages = Math.max(1, Math.ceil((users.data?.total ?? 0) / (users.data?.size ?? 20)));

  const refresh = () => {
    invalidateSwr('admin:users');
    users.refetch();
  };

  const runAction = async (id: number, action: () => Promise<unknown>, successMsg: string) => {
    setBusyId(id);
    try {
      await action();
      refresh();
      toast.success(successMsg);
    } catch (err) {
      toast.error(getErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const onChangeRole = async (row: AdminUserRow) => {
    const next = row.role === 'ADMIN' ? 'USER' : 'ADMIN';
    const label = roleLabel(next);
    if (
      !(await confirm({
        title: `确认将「${row.username}」角色改为${label}？`,
        confirmText: '确认',
      }))
    ) {
      return;
    }
    await runAction(row.id, () => adminUserApi.setRole(row.id, next), `角色已改为${label}`);
  };

  const onChangeStatus = async (row: AdminUserRow) => {
    const disabling = row.status === 1;
    if (
      !(await confirm({
        title: `确认${disabling ? '禁用' : '启用'}「${row.username}」？`,
        danger: disabling,
        confirmText: disabling ? '禁用' : '启用',
      }))
    ) {
      return;
    }
    await runAction(
      row.id,
      () => adminUserApi.setStatus(row.id, disabling ? 0 : 1),
      disabling ? '已禁用（其现有登录将失效）' : '已启用'
    );
  };

  const onResetPassword = async () => {
    if (!resetTarget) return;
    await runAction(
      resetTarget.id,
      () => adminUserApi.resetPassword(resetTarget.id, newPassword),
      '密码已重置，请告知用户重新登录'
    );
    setResetTarget(null);
    setNewPassword('');
  };

  const columns: DataTableColumn<AdminUserRow>[] = [
    { key: 'username', header: '用户名' },
    { key: 'email', header: '邮箱' },
    { key: 'role', header: '角色', render: (r) => roleLabel(r.role) },
    { key: 'status', header: '状态', render: (r) => statusLabel(r.status) },
    {
      key: 'createdAt',
      header: '注册时间',
      render: (r) => (r.createdAt ? r.createdAt.replace('T', ' ').slice(0, 16) : '—'),
    },
    {
      key: 'actions',
      header: '操作',
      render: (r) => (
        <div className="flex gap-2">
          {/* CW-D7：按钮级权限（user:role/user:status/user:password） */}
          <Can code="user:role">
            <button
              type="button"
              disabled={busyId === r.id || r.id === meId}
              onClick={() => onChangeRole(r)}
              className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
            >
              {r.role === 'ADMIN' ? '降为用户' : '升为管理员'}
            </button>
          </Can>
          <Can code="user:status">
            <button
              type="button"
              disabled={busyId === r.id || r.id === meId}
              onClick={() => onChangeStatus(r)}
              className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
            >
              {r.status === 1 ? '禁用' : '启用'}
            </button>
          </Can>
          <Can code="user:password">
            <button
              type="button"
              disabled={busyId === r.id}
              onClick={() => {
                setResetTarget(r);
                setNewPassword('');
              }}
              className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
            >
              重置密码
            </button>
          </Can>
        </div>
      ),
    },
  ];

  return (
    <div className="space-y-4" data-testid="admin-users-page">
      {/* CX-D5b：筛选栏外壳收敛 FilterBar（容器+计数展示；setPage(1) 联动留页内） */}
      <FilterBar total={users.data?.total ?? 0} unit="人">
        <input
          value={keywordInput}
          onChange={(e) => {
            setKeywordInput(e.target.value);
            setPage(1);
          }}
          placeholder="用户名/邮箱前缀"
          className="rounded-lg border border-line bg-transparent px-3 py-1.5 text-sm focus-ring"
        />
        <select
          value={role}
          onChange={(e) => {
            setRole(e.target.value);
            setPage(1);
          }}
          className="rounded-lg border border-line bg-transparent px-2 py-1.5 text-sm focus-ring"
        >
          <option value="">全部角色</option>
          <option value="USER">普通用户</option>
          <option value="ADMIN">管理员</option>
        </select>
      </FilterBar>

      <DataTable
        columns={columns}
        rows={rows}
        rowKey={(r) => r.id}
        loading={users.loading}
        error={users.error}
        onRetry={users.refetch}
        emptyMessage="暂无用户"
        page={page}
        totalPages={totalPages}
        onPageChange={setPage}
      />

      {/* CX-D4：手写遮罩并入共享 Dialog；口令已输入=未保存态，Esc/遮罩拒关 */}
      <Dialog
        open={!!resetTarget}
        onClose={() => setResetTarget(null)}
        hideClose
        ariaLabel="重置口令"
        beforeClose={() => !newPassword.trim()}
        className="surface-overlay w-80 max-w-none rounded-xl p-4"
      >
        {resetTarget ? (
          <div className="space-y-3" data-testid="reset-dialog">
            <p className="text-sm font-medium">为「{resetTarget.username}」设置新密码</p>
            <input
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              placeholder="8~64 位，需含字母与数字"
              className="w-full rounded-lg border border-line bg-transparent px-3 py-1.5 text-sm focus-ring"
            />
            <div className="flex justify-end gap-2">
              <button
                type="button"
                onClick={() => setResetTarget(null)}
                className="rounded-lg px-3 py-1.5 text-sm bg-surface-2 hover:bg-surface-3 focus-ring"
              >
                取消
              </button>
              <button
                type="button"
                onClick={onResetPassword}
                className="rounded-lg px-3 py-1.5 text-sm bg-brand-500 text-white focus-ring"
              >
                确认重置
              </button>
            </div>
          </div>
        ) : null}
      </Dialog>
    </div>
  );
}
