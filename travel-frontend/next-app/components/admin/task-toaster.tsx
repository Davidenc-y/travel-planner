'use client';

// CW-D5a：任务 toaster（右下角堆叠 ≤3 张 + 查看全部；× 关闭；SUCCESS 5s 自动收起；FAILED/PARTIAL 常驻）。
import { useEffect } from 'react';
import Link from 'next/link';
import { useTaskStore } from '@/lib/task-store';
import { statusLabel, errorMessage } from '@/lib/admin-task-presentation';

const AUTO_HIDE_MS = 5000;
const MAX_CARDS = 3;
const TERMINAL_SUCCESS = 'SUCCESS';

export function TaskToaster() {
  const { visibleTasks, dismiss } = useTaskStore();
  const cards = visibleTasks.slice(-MAX_CARDS);
  const total = visibleTasks.length;

  // SUCCESS 5s 自动收起（dismissed 语义=从堆叠隐藏但不删记录）
  useEffect(() => {
    const timers = visibleTasks
      .filter((t) => String(t.status) === TERMINAL_SUCCESS)
      .map((t) => setTimeout(() => dismiss(t.taskId), AUTO_HIDE_MS));
    return () => timers.forEach(clearTimeout);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visibleTasks.map((t) => `${t.taskId}:${t.status}`).join(',')]);

  if (total === 0) return null;

  return (
    <div
      className="surface-raised fixed bottom-20 right-4 z-40 flex w-72 flex-col gap-2 rounded-xl border border-line p-3 shadow-lg"
      data-testid="task-toaster"
    >
      {cards.map((t) => {
        const failed = String(t.status) === 'FAILED' || String(t.status) === 'PARTIAL';
        return (
          <div key={t.taskId} className="rounded-lg border border-line bg-surface p-2" data-testid="task-toast">
            <div className="flex items-center justify-between gap-2">
              <p className="truncate text-xs font-medium">
                任务 {t.taskId.slice(0, 8)}… · {statusLabel(t.status)}
              </p>
              <button
                type="button"
                aria-label="关闭"
                onClick={() => dismiss(t.taskId)}
                className="text-ink-faint hover:text-ink focus-ring rounded"
              >
                ×
              </button>
            </div>
            <div className="mt-1 h-1.5 w-full rounded bg-surface-2 overflow-hidden">
              <div
                className="h-full bg-brand-500 transition-all"
                style={{
                  width: `${
                    t.total
                      ? Math.min(100, Math.round((((t.done ?? 0) + (t.failed ?? 0)) / t.total) * 100))
                      : 0
                  }%`,
                }}
              />
            </div>
            <p className="mt-1 text-xs text-ink-faint">
              {t.total != null ? `${t.done ?? 0}/${t.total} 已完成${t.failed ? `，失败 ${t.failed}` : ''}` : '等待执行…'}
            </p>
            {failed ? (
              <p className="mt-1 text-xs text-red-500">{errorMessage(t.errorCode, t.userMessage)}</p>
            ) : null}
            {t.stage ? <p className="text-xs text-ink-faint">{t.stage}</p> : null}
          </div>
        );
      })}
      {total > MAX_CARDS ? (
        <Link href="/admin/tasks" className="text-xs text-brand-500 hover:underline">
          查看全部 {total} 项
        </Link>
      ) : null}
    </div>
  );
}
