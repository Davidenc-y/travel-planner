'use client';

// CW-D5b：任务中心页（DataTable + status/type 筛选 + 服务端分页 + 重试/详情操作）。
import { useCallback, useEffect, useState } from 'react';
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

interface TaskRow extends TaskView {
  id: string;
}

const TERMINAL = ['SUCCESS', 'PARTIAL', 'FAILED'];

function durationText(t: TaskView): string {
  if (!t.createdAt || !t.finishedAt) return '—';
  const ms = new Date(t.finishedAt).getTime() - new Date(t.createdAt).getTime();
  return formatDurationShort(ms > 0 ? ms : undefined) || '—';
}

export default function AdminTasksPage() {
  const [status, setStatus] = useState('');
  const [type, setType] = useState('');
  const [page, setPage] = useState(1);
  const pageSize = 20;
  const [rows, setRows] = useState<TaskRow[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const { upsert } = useTaskStore();

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await adminTaskApi.list({
        status: status || undefined,
        type: type || undefined,
        page,
        size: pageSize,
      });
      const data = res.data.data;
      setRows((data?.rows ?? []).map((t) => ({ ...t, id: t.taskId })));
      setTotal(data?.total ?? 0);
    } catch (err) {
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [status, type, page]);

  useEffect(() => {
    void load();
  }, [load]);

  const totalPages = Math.max(1, Math.ceil(total / pageSize));

  const handleRetry = async (row: TaskRow) => {
    setBusyId(row.taskId);
    try {
      const res = await adminTaskApi.retry(row.taskId);
      const newId = res.data.data?.taskId ?? '';
      toast.success(`已重新发起：${newId || row.taskId}`);
      upsert({ ...row, taskId: newId || row.taskId, status: 'PENDING', done: 0, failed: 0, error: undefined });
      void load();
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

      <div className="flex gap-2">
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
          {['PENDING', 'RUNNING', 'SUCCESS', 'PARTIAL', 'FAILED'].map((s) => (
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
          {['SINGLE', 'BATCH', 'SCAN'].map((t) => (
            <option key={t} value={t}>
              {t}
            </option>
          ))}
        </select>
        <span className="self-center text-xs text-ink-faint">共 {total} 条</span>
      </div>

      {error ? (
        <ErrorState message={error} />
      ) : (
        <DataTable
          columns={columns}
          rows={rows}
          rowKey={(r) => r.id}
          loading={loading}
          error={error}
          onRetry={load}
          emptyMessage="暂无任务"
          page={page}
          totalPages={totalPages}
          onPageChange={setPage}
        />
      )}
    </div>
  );
}
