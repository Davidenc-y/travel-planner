'use client';

import { useEffect, useRef } from 'react';
import { adminAttractionApi } from '@/lib/api/admin';
import { usePolling } from '@/hooks/use-polling';

/**
 * CV-D8b：任务进度卡（taskId 轮询 1s；until=终态 SUCCESS/PARTIAL/FAILED 即停）。
 * FAILED/PARTIAL → 行内"重试重建"（onRetry=reindex 换新 taskId=父组件 key 重挂）。
 * SUCCESS → onDone 回调一次（父面 toast+刷新行；ref 幂等面）。
 */
export interface EtlTaskSnapshot {
  status?: string;
  total?: number;
  done?: number;
  failed?: number;
  error?: string;
}

const TERMINAL = ['SUCCESS', 'PARTIAL', 'FAILED'];

export function TaskProgressCard({
  taskId,
  onRetry,
  onDone,
  retrying,
}: {
  taskId: string;
  onRetry: () => void;
  onDone: (status: string) => void;
  retrying?: boolean;
}) {
  const task = usePolling<EtlTaskSnapshot>(
    async () => {
      const res = await adminAttractionApi.task(taskId);
      return (res.data.data ?? {}) as EtlTaskSnapshot;
    },
    1000,
    { until: (t) => TERMINAL.includes(String(t?.status)) }
  );

  const t = task.data;
  const status = String(t?.status ?? 'PENDING');
  const doneRef = useRef(false);

  useEffect(() => {
    if (t && String(t.status) === 'SUCCESS' && !doneRef.current) {
      doneRef.current = true;
      onDone('SUCCESS');
    }
  }, [t, onDone]);

  const pct =
    t && t.total ? Math.min(100, Math.round((((t.done ?? 0) + (t.failed ?? 0)) / t.total) * 100)) : 0;

  return (
    <div className="rounded-xl border border-line bg-background p-3 shadow-lg" data-testid="task-progress">
      <p className="text-xs font-medium">
        任务 {taskId.slice(0, 8)}… · 状态 {status}
      </p>
      <div className="mt-2 h-2 w-56 rounded bg-surface-2 overflow-hidden">
        <div className="h-full bg-brand-500 transition-all" style={{ width: `${pct}%` }} />
      </div>
      <p className="mt-1 text-xs text-ink-faint">
        {t?.total != null
          ? `${t.done ?? 0}/${t.total} 已完成${t.failed ? `，失败 ${t.failed}` : ''}`
          : '等待执行…'}
      </p>
      {t?.error ? <p className="mt-1 text-xs text-red-500">{t.error}</p> : null}
      {(status === 'FAILED' || status === 'PARTIAL') && !retrying ? (
        <button
          type="button"
          onClick={onRetry}
          className="mt-2 rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring"
        >
          重试重建
        </button>
      ) : null}
    </div>
  );
}
