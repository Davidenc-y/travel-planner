'use client';

// CW-D5b：任务中心页（DataTable + status/type 筛选 + 服务端分页 + 重试/详情操作）。
import { useCallback, useState } from 'react';
import { toast } from 'sonner';
import { PageHeader } from '@/components/ui/page-header';
import { DataTable, type DataTableColumn } from '@/components/ui/data-table';
import { ErrorState } from '@/components/ui/error-state';
import { getErrorMessage } from '@/lib/api/http';
import { adminTaskApi, type TaskView } from '@/lib/api/admin';
import { useTaskStore } from '@/lib/task-store';
import { statusLabel, stageLabel, errorMessage } from '@/lib/admin-task-presentation';
import { TaskDetailDrawer } from '@/components/admin/task-detail-drawer';
import { Can } from '@/components/admin/can';
import { formatDurationShort } from '@/lib/time-format';
import { FilterBar } from '@/components/ui/filter-bar';
import { useApiQuery, invalidateApiQuery } from '@/lib/use-api-query';
import { DEFAULT_ADMIN_PAGE_SIZE } from '@/lib/constants';

interface TaskRow extends TaskView {
  id: string;
}

import { TERMINAL_TASK_STATUSES } from '@/lib/task-store';
import { TASK_STATUSES, TASK_TYPES } from '@/lib/constants';

const TERMINAL = TERMINAL_TASK_STATUSES;

function durationText(t: TaskView): string {
  if (!t.createdAt || !t.finishedAt) return '—';
  const ms = new Date(t.finishedAt).getTime() - new Date(t.createdAt).getTime();
  return formatDurationShort(ms > 0 ? ms : undefined) || '—';
}

export default function AdminTasksPage() {
  const [status, setStatus] = useState('');
  const [type, setType] = useState('');
  const [page, setPage] = useState(1);
  const pageSize = DEFAULT_ADMIN_PAGE_SIZE;
  const [busyId, setBusyId] = useState<string | null>(null);
  const [retryNotice, setRetryNotice] = useState('');
  const { upsert, byId } = useTaskStore();

  // CX-D7b：7 个手写 useState/load() 收敛 useApiQuery（deps=[status,type,page]；
  // cacheKey 随参数后缀——静态键会跨筛选误用旧键数据，useApiQuery 契约明载）
  const list = useApiQuery<{ rows?: TaskView[]; total?: number }>(
    useCallback(
      () =>
        adminTaskApi
          .list({ status: status || undefined, type: type || undefined, page, size: pageSize })
          .then((res) => res.data.data ?? { rows: [], total: 0 }),
      [status, type, page, pageSize],
    ),
    [status, type, page],
    { cacheKey: `admin:tasks:${status}:${type}:${page}` },
  );
  // CY-B6：表格行合并任务 store 的实时状态（store 里有该任务=用它的最新状态覆盖列表旧状态）
  const rows: TaskRow[] = (list.data?.rows ?? []).map((t) => {
    const live = byId[t.taskId];
    return { ...t, ...(live ?? {}), id: t.taskId };
  });
  const total = list.data?.total ?? 0;

  const totalPages = Math.max(1, Math.ceil(total / pageSize));

  const handleRetry = async (row: TaskRow) => {
    setBusyId(row.taskId);
    try {
      const res = await adminTaskApi.retry(row.taskId);
      const newId = res.data.data?.taskId ?? '';
      toast.success(`已重新发起：${newId || row.taskId}`);
      setRetryNotice(`已重新发起任务 #${newId || row.taskId}，进度见右下角通知`);
      upsert({ ...row, taskId: newId || row.taskId, status: 'PENDING', done: 0, failed: 0, error: undefined });
      invalidateApiQuery('admin:tasks'); // CX-D7b：retry→upsert→invalidate 时序（原 void load() 同效）
    } catch (err) {
      toast.error(getErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const columns: DataTableColumn<TaskRow>[] = [
    { key: 'taskType', header: '类型', render: (r) => r.taskType ?? '—' },
    {
      key: 'target',
      header: '目标',
      render: (r) => r.targetName ?? (r.targetId != null ? `#${r.targetId}` : '—'),
    },
    { key: 'status', header: '状态', render: (r) => statusLabel(r.status) },
    {
      key: 'progress',
      header: '进度',
      render: (r) =>
        r.total != null ? `${r.done ?? 0}/${r.total} 已完成${r.failed ? `，失败 ${r.failed}` : ''}` : '—',
    },
    { key: 'stage', header: '阶段', render: (r) => stageLabel(r.stage) || '—' },
    {
      key: 'createdAt',
      header: '开始时间',
      render: (r) => (r.createdAt ? r.createdAt.replace('T', ' ').slice(0, 19) : '—'),
    },
    { key: 'duration', header: '耗时', render: durationText },
    {
      key: 'actions',
      header: '操作',
      render: (r) => (
        <div className="flex gap-2">
          {TERMINAL.includes(String(r.status)) && r.targetId != null ? (
            <Can code="task:retry">
              <button
                type="button"
                disabled={busyId === r.taskId}
                onClick={() => handleRetry(r)}
                className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring disabled:opacity-40"
              >
                重试
              </button>
            </Can>
          ) : null}
          <TaskDetailDrawer error={r.error} errorCode={r.errorCode} />
        </div>
      ),
    },
  ];

  return (
    <div className="space-y-4" data-testid="admin-tasks-page">
      <PageHeader title="任务中心" description="ETL / 重索引任务进度与重试" />

      {retryNotice && (
        <p role="status" className="mb-2 text-sm text-ink-secondary">{retryNotice}</p>
      )}

      {/* CX-D5b：筛选栏外壳收敛 FilterBar（原壳 gap-2+计数 self-center text-xs，类面保持） */}
      <FilterBar
        total={total}
        className="gap-2"
        countClassName="self-center text-xs text-ink-faint"
      >
        <select
          value={status}
          onChange={(e) => {
            setStatus(e.target.value);
            setPage(1);
          }}
          aria-label="状态筛选"
          className="rounded-lg border border-line bg-surface px-2 py-1.5 text-sm focus-ring"
        >
          <option value="">全部状态</option>
          {TASK_STATUSES.map((s) => (
            <option key={s} value={s}>
              {statusLabel(s)}
            </option>
          ))}
        </select>
        <select
          value={type}
          onChange={(e) => {
            setType(e.target.value);
            setPage(1);
          }}
          aria-label="类型筛选"
          className="rounded-lg border border-line bg-surface px-2 py-1.5 text-sm focus-ring"
        >
          <option value="">全部类型</option>
          {TASK_TYPES.map((t) => (
            <option key={t} value={t}>
              {t}
            </option>
          ))}
        </select>
      </FilterBar>

      {list.error ? (
        <ErrorState message={list.error} />
      ) : (
        <DataTable
          columns={columns}
          rows={rows}
          rowKey={(r) => r.id}
          loading={list.loading}
          error={list.error}
          onRetry={list.refetch}
          emptyMessage="暂无任务"
          page={page}
          totalPages={totalPages}
          onPageChange={setPage}
        />
      )}
    </div>
  );
}
