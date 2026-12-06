'use client';

// CW-D5a：全局任务状态单点（Context store；sessionStorage 持久化 order 列表）。
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import type { ReactNode } from 'react';
import { adminTaskApi, type TaskView } from '@/lib/api/admin';

import { ADMIN_TASKS_KEY as STORAGE_KEY } from './storage-keys';
// CX-D7a：终态清单语义化导出（tasks 页筛选下拉同源）
export const TERMINAL_TASK_STATUSES: readonly string[] = ['SUCCESS', 'PARTIAL', 'FAILED'];
const TERMINAL = TERMINAL_TASK_STATUSES;

interface TaskState {
  byId: Record<string, TaskView>;
  order: string[];
  dismissed: string[];
}

interface TaskStoreValue extends TaskState {
  upsert: (task: TaskView) => void;
  upsertMany: (tasks: TaskView[]) => void;
  dismiss: (taskId: string) => void;
  restore: (taskId: string) => void;
  activeIds: string[];
  visibleTasks: TaskView[];
}

const TaskContext = createContext<TaskStoreValue | null>(null);

export function TaskProvider({ children }: { children: ReactNode }) {
  const [state, setState] = useState<TaskState>({ byId: {}, order: [], dismissed: [] });
  const hydrateRef = useRef(false);

  // 挂载时回读 sessionStorage 的 order 列表，对非终态 id 续查
  useEffect(() => {
    if (hydrateRef.current) return;
    hydrateRef.current = true;
    try {
      const raw = sessionStorage.getItem(STORAGE_KEY);
      if (!raw) return;
      const saved = JSON.parse(raw) as { order?: string[] };
      const ids = Array.isArray(saved.order) ? saved.order : [];
      if (ids.length === 0) return;
      setState((prev) => {
        const next = { ...prev };
        for (const id of ids) {
          if (!next.order.includes(id)) next.order.push(id);
        }
        return next;
      });
      const pending = ids.filter((id) => !TERMINAL.includes(String(state.byId[id]?.status)));
      if (pending.length > 0) {
        adminTaskApi
          .tasksByIds(pending)
          .then((res) => {
            const rows = res.data.data?.rows ?? [];
            if (rows.length > 0) applyMany(rows);
          })
          .catch(() => {});
      }
    } catch {
      // 损坏存档静默丢弃
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // order 列表持久化（byId 不落盘——续查补齐）
  useEffect(() => {
    try {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ order: state.order }));
    } catch {
      // 隐私模式配额满静默
    }
  }, [state.order]);

  const applyMany = useCallback((tasks: TaskView[]) => {
    setState((prev) => {
      const byId = { ...prev.byId };
      const order = [...prev.order];
      let changed = false;
      for (const t of tasks) {
        if (!t?.taskId) continue;
        const existing = prev.byId[t.taskId];
        if (existing && JSON.stringify(existing) === JSON.stringify(t)) continue;   // CX-D1：等值短路
        byId[t.taskId] = t;
        changed = true;
        if (!order.includes(t.taskId)) order.push(t.taskId);
      }
      if (!changed) return prev;   // CX-D1：全等值不换引用
      return { ...prev, byId, order };
    });
  }, []);

  const upsert = useCallback((task: TaskView) => applyMany([task]), [applyMany]);
  const upsertMany = useCallback((tasks: TaskView[]) => applyMany(tasks), [applyMany]);

  const dismiss = useCallback((taskId: string) => {
    setState((prev) =>
      prev.dismissed.includes(taskId)
        ? prev
        : { ...prev, dismissed: [...prev.dismissed, taskId] },
    );
  }, []);

  const restore = useCallback((taskId: string) => {
    setState((prev) => ({
      ...prev,
      dismissed: prev.dismissed.filter((id) => id !== taskId),
    }));
  }, []);

  const value = useMemo<TaskStoreValue>(() => {
    const activeIds = state.order.filter((id) => {
      const st = String(state.byId[id]?.status ?? 'PENDING');
      return !TERMINAL.includes(st);
    });
    const visibleTasks = state.order
      .filter((id) => !state.dismissed.includes(id))
      .map((id) => state.byId[id])
      .filter(Boolean);
    return { ...state, upsert, upsertMany, dismiss, restore, activeIds, visibleTasks };
  }, [state, upsert, upsertMany, dismiss, restore]);

  return <TaskContext.Provider value={value}>{children}</TaskContext.Provider>;
}

export function useTaskStore(): TaskStoreValue {
  const ctx = useContext(TaskContext);
  if (!ctx) {
    throw new Error('useTaskStore must be used within TaskProvider');
  }
  return ctx;
}
