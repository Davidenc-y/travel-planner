import type { ReactNode } from 'react';
import { cn } from '@/lib/utils';

/**
 * CX-D5a：卡壳单源（cards.tsx 等手写 `rounded-xl border border-line bg-surface p-4`
 * + `h2 mb-3 text-sm font-medium` 收敛）+ 既有"加载失败+重试"块
 * （`mt-1 text-xs text-red-600` + `ml-2 underline` 重试按钮）。
 */
export function Card({
  title,
  actions,
  error,
  onRetry,
  ariaLabel,
  className,
  children,
}: {
  title?: ReactNode;
  /** 标题行右侧动作槽（提供时标题行转 flex 两端布局） */
  actions?: ReactNode;
  /** AW-6 风格：非空时标题下方红色提示 + 可选重试 */
  error?: string | null;
  onRetry?: () => void;
  ariaLabel?: string;
  className?: string;
  children: ReactNode;
}) {
  return (
    <section className={cn('rounded-xl border border-line bg-surface p-4', className)} aria-label={ariaLabel}>
      {title || actions ? (
        <div className={cn('mb-3', actions && 'flex items-center justify-between gap-2')}>
          <h2 className="text-sm font-medium">{title}</h2>
          {actions}
        </div>
      ) : null}
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">
              重试
            </button>
          )}
        </div>
      ) : null}
      {children}
    </section>
  );
}
