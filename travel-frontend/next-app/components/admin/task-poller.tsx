'use client';

// CW-D5a：全站唯一任务轮询点（有活动任务 1s 轮询；无活动任务不轮询——enabled=false，
// "空闲 5s"档不可达；隐藏暂停由 usePolling 承担）。CX-D7b 注释与实现对齐。
import { useEffect, useMemo, useRef } from 'react';
import { adminTaskApi } from '@/lib/api/admin';
import { usePolling } from '@/hooks/use-polling';
import { useTaskStore } from '@/lib/task-store';

export function TaskPoller() {
  const { activeIds, upsertMany } = useTaskStore();
  const idsKey = useMemo(() => activeIds.join(','), [activeIds]);
  const idsKeyRef = useRef(idsKey);
  idsKeyRef.current = idsKey;

  const fetcher = async () => {
    const ids = idsKeyRef.current.split(',').filter(Boolean);
    if (ids.length === 0) return { rows: [] };
    const res = await adminTaskApi.tasksByIds(ids);
    return res.data.data ?? { rows: [] };
  };

  const { data, error } = usePolling(fetcher, activeIds.length > 0 ? 1000 : 5000, {
    enabled: activeIds.length > 0,
  });

  useEffect(() => {
    const rows = (data as { rows?: Array<never> } | null)?.rows;
    if (rows && rows.length > 0) {
      upsertMany(rows as never);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data]);

  if (error) {
    // 连接中断观测面（真实 UI 呈现归 TaskToaster）
    return (
      <div className="sr-only" data-testid="task-poller-error">
        连接中断，重试中…
      </div>
    );
  }
  return null;
}
