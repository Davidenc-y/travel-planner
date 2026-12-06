import type { ReactNode } from 'react';
import { cn } from '@/lib/utils';

/**
 * CX-D5a：筛选栏外壳单源（管理页/前台列表页手写 `flex items-center gap-3`
 * 行 + 尾部 `共 N 条` 计数收敛）。只做容器与计数展示——筛选语义与
 * `setPage(1)` 联动留在各页（不抽逻辑）。
 */
export function FilterBar({
  total,
  unit = '条',
  resetKey,
  className,
  countClassName,
  children,
}: {
  /** 非空时尾部渲染 `共 {total} {unit}`（`text-sm text-ink-faint`） */
  total?: number | null;
  /** 计数单位（默认"条"；用户页传"人"） */
  unit?: string;
  /** 变更时重挂载 children（React key 复位筛选控件态的逃生口；页面自行管理时机） */
  resetKey?: string | number;
  className?: string;
  /** 计数 span 类覆盖（默认 `text-sm text-ink-faint`；任务中心原为 self-center text-xs） */
  countClassName?: string;
  children: ReactNode;
}) {
  return (
    <div key={resetKey} className={cn('flex items-center gap-3', className)}>
      {children}
      {total != null ? (
        <span className={countClassName ?? 'text-sm text-ink-faint'}>共 {total} {unit}</span>
      ) : null}
    </div>
  );
}
