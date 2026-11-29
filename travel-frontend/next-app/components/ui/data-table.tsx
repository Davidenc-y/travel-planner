'use client';

import { ReactNode, useMemo, useState } from 'react';
import { ArrowDown, ArrowUp, ArrowUpDown } from 'lucide-react';
import { cn } from '@/lib/utils';
import { ListState } from './list-state';
import { Pagination } from './pagination';

/**
 * CV-D6b：通用数据表（泛型列定义+可选排序+三态复用 ListState+Pagination 组合）。
 * 三态（loading/error/empty）由 ListState 承载=既有骨架/错误/空态组件零重复；
 * 分页为可选组合（page/totalPages/onPageChange 齐备才渲染）。
 */
export interface DataTableColumn<T> {
  key: string;
  header: ReactNode;
  render?: (row: T) => ReactNode;
  /** 可选排序：提供 sortValue 即可点击表头切换 asc/desc */
  sortValue?: (row: T) => string | number;
  className?: string;
}

export interface DataTableProps<T> {
  columns: DataTableColumn<T>[];
  rows: T[];
  rowKey: (row: T) => string | number;
  loading?: boolean;
  error?: string | null;
  emptyMessage?: string;
  onRetry?: () => void;
  page?: number;
  totalPages?: number;
  onPageChange?: (page: number) => void;
  onRowClick?: (row: T) => void;
  className?: string;
}

export function DataTable<T>({
  columns,
  rows,
  rowKey,
  loading,
  error,
  emptyMessage = '暂无数据',
  onRetry,
  page,
  totalPages,
  onPageChange,
  onRowClick,
  className,
}: DataTableProps<T>) {
  const [sort, setSort] = useState<{ key: string; dir: 'asc' | 'desc' } | null>(null);

  const sorted = useMemo(() => {
    if (!sort) return rows;
    const col = columns.find((c) => c.key === sort.key);
    if (!col?.sortValue) return rows;
    const copy = [...rows].sort((a, b) => {
      const av = col.sortValue!(a);
      const bv = col.sortValue!(b);
      if (av < bv) return -1;
      if (av > bv) return 1;
      return 0;
    });
    return sort.dir === 'desc' ? copy.reverse() : copy;
  }, [rows, sort, columns]);

  const toggleSort = (key: string) => {
    setSort((cur) => {
      if (cur?.key !== key) return { key, dir: 'asc' };
      if (cur.dir === 'asc') return { key, dir: 'desc' };
      return null;
    });
  };

  return (
    <ListState loading={loading ?? false} error={error ?? null} empty={rows.length === 0} emptyMessage={emptyMessage} onRetry={onRetry}>
      <div className={cn('overflow-x-auto', className)}>
        <table className="w-full text-sm" data-testid="data-table">
          <thead>
            <tr className="border-b border-line text-left text-ink-secondary">
              {columns.map((col) => (
                <th key={col.key} className={cn('px-3 py-2 font-medium', col.className)}>
                  {col.sortValue ? (
                    <button
                      type="button"
                      className="inline-flex items-center gap-1 hover:text-ink focus-ring rounded"
                      onClick={() => toggleSort(col.key)}
                      aria-label={`排序 ${typeof col.header === 'string' ? col.header : col.key}`}
                    >
                      {col.header}
                      {sort?.key === col.key ? (
                        sort.dir === 'asc' ? (
                          <ArrowUp className="h-3.5 w-3.5" />
                        ) : (
                          <ArrowDown className="h-3.5 w-3.5" />
                        )
                      ) : (
                        <ArrowUpDown className="h-3.5 w-3.5 opacity-50" />
                      )}
                    </button>
                  ) : (
                    col.header
                  )}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {sorted.map((row) => (
              <tr
                key={rowKey(row)}
                onClick={onRowClick ? () => onRowClick(row) : undefined}
                className={cn(
                  'border-b border-line/60 hover:bg-surface-2 transition-colors',
                  onRowClick && 'cursor-pointer'
                )}
              >
                {columns.map((col) => (
                  <td key={col.key} className={cn('px-3 py-2 align-middle', col.className)}>
                    {col.render ? col.render(row) : String((row as Record<string, unknown>)[col.key] ?? '')}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {page !== undefined && totalPages !== undefined && onPageChange ? (
        <div className="mt-3 flex justify-end">
          <Pagination page={page} totalPages={totalPages} onChange={onPageChange} />
        </div>
      ) : null}
    </ListState>
  );
}
