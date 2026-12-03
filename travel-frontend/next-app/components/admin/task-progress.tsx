'use client';

// CW-D5a：任务进度卡改纯展示（轮询归 TaskPoller 单点；状态由 TaskStore 下发）。
import { adminAttractionApi } from '@/lib/api/admin';
import type { TaskView } from '@/lib/api/admin';
import { statusLabel, stageLabel, errorMessage } from '@/lib/admin-task-presentation';
import { TaskDetailDrawer } from '@/components/admin/task-detail-drawer';

export function TaskProgressCard({
  task,
  onRetry,
  onDismiss,
  retrying,
}: {
  task: TaskView;
  onRetry?: (task: TaskView) => void;
  onDismiss?: (taskId: string) => void;
  retrying?: boolean;
}) {
  const t = task;
  const status = String(t.status ?? 'PENDING');
  const pct =
    t.total ? Math.min(100, Math.round((((t.done ?? 0) + (t.failed ?? 0)) / t.total) * 100)) : 0;
  const failed = status === 'FAILED' || status === 'PARTIAL';

  return (
    <div className="surface-raised rounded-xl border border-line p-3 shadow-lg" data-testid="task-progress">
      <div className="flex items-center justify-between gap-2">
        <p className="text-xs font-medium">
          任务 {t.taskId.slice(0, 8)}… · {statusLabel(t.status)}
          {stageLabel(t.stage) ? ` · ${stageLabel(t.stage)}` : ''}
        </p>
        {onDismiss ? (
          <button
            type="button"
            aria-label="关闭"
            onClick={() => onDismiss(t.taskId)}
            className="text-ink-faint hover:text-ink focus-ring rounded"
          >
            ×
          </button>
        ) : null}
      </div>
      <div className="mt-2 h-2 w-56 rounded bg-surface-2 overflow-hidden">
        <div className="h-full bg-brand-500 transition-all" style={{ width: `${pct}%` }} />
      </div>
      <p className="mt-1 text-xs text-ink-faint">
        {t.total != null
          ? `${t.done ?? 0}/${t.total} 已完成${t.failed ? `，失败 ${t.failed}` : ''}`
          : '等待执行…'}
      </p>
      {failed ? (
        <p className="mt-1 text-xs text-red-500">{errorMessage(t.errorCode, t.userMessage)}</p>
      ) : null}
      <TaskDetailDrawer error={t.error} errorCode={t.errorCode} />
      {failed && !retrying && onRetry ? (
        <button
          type="button"
          onClick={() => onRetry(t)}
          className="mt-2 rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring"
        >
          重试重建
        </button>
      ) : null}
    </div>
  );
}

/** CW-D5a：保留旧调用兼容（attractions 页仍可用 reindex 换新 taskId）。 */
export { adminAttractionApi };
