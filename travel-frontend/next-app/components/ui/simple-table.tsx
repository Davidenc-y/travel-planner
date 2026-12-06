import type { ReactNode } from 'react';

/**
 * CX-D5a：纯展示表格（手写 `<table className="w-full text-sm">` 的单源收敛）。
 * 不引入排序/分页/三态——那是 DataTable 的职责；本组件只固化既有手写类名。
 * 两族（CX-D5b 实测盘点）：dense=管理列表密度族（表头 `border-b border-line
 * text-left text-ink-secondary` + `px-3 py-2 font-medium`，行 `border-b border-line/60`，
 * 单元格 `px-3 py-2`）；compact=看板紧凑族（表头 `text-left text-ink-faint` + `py-1`，
 * 行 `border-t border-line`，单元格 `py-1.5`）。空态单行 `px-3 py-4 text-center
 * text-ink-faint`（dense 形态）。
 */
export type SimpleTableVariant = 'dense' | 'compact';

export interface SimpleTableColumn<T> {
  key: string;
  header: ReactNode;
  /** 行单元格自定义渲染（缺省=直接显示该字段值） */
  render?: (row: T, index: number) => ReactNode;
  /** 追加到 td 的类（如 `text-right`） */
  className?: string;
  /** 追加到 th 的类（如 `text-right`） */
  headerClassName?: string;
}

const VARIANTS: Record<SimpleTableVariant, {
  headRow: string;
  headCell: string;
  row: string;
  cell: string;
}> = {
  dense: {
    headRow: 'border-b border-line text-left text-ink-secondary',
    headCell: 'px-3 py-2 font-medium',
    row: 'border-b border-line/60',
    cell: 'px-3 py-2',
  },
  compact: {
    headRow: 'text-left text-ink-faint',
    headCell: 'py-1',
    row: 'border-t border-line',
    cell: 'py-1.5',
  },
};

export function SimpleTable<T>({
  columns,
  rows,
  rowKey,
  rowClassName,
  emptyMessage,
  variant = 'dense',
  className,
  testId,
}: {
  columns: SimpleTableColumn<T>[];
  rows: T[];
  rowKey: (row: T, index: number) => string | number;
  /** 行类覆盖（如"非模型桶"分隔行 `border-t border-line text-ink-faint`；缺省=族默认） */
  rowClassName?: (row: T, index: number) => string;
  /** 空态单行文案（形态=既有手写 `px-3 py-4 text-center text-ink-faint`） */
  emptyMessage?: string;
  variant?: SimpleTableVariant;
  /** 追加到 table 的类（如 `mt-3`） */
  className?: string;
  testId?: string;
}) {
  const v = VARIANTS[variant];
  const colSpan = columns.length;
  return (
    <table className={`w-full text-sm${className ? ` ${className}` : ''}`} data-testid={testId}>
      <thead>
        <tr className={v.headRow}>
          {columns.map((c) => (
            <th key={c.key} className={c.headerClassName ? `${v.headCell} ${c.headerClassName}` : v.headCell}>
              {c.header}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {rows.map((row, i) => (
          <tr key={rowKey(row, i)} className={rowClassName ? rowClassName(row, i) || v.row : v.row}>
            {columns.map((c) => (
              <td key={c.key} className={c.className ? `${v.cell} ${c.className}` : v.cell}>
                {c.render ? c.render(row, i) : String((row as Record<string, unknown>)[c.key] ?? '')}
              </td>
            ))}
          </tr>
        ))}
        {rows.length === 0 && emptyMessage ? (
          <tr>
            <td colSpan={colSpan} className="px-3 py-4 text-center text-ink-faint">
              {emptyMessage}
            </td>
          </tr>
        ) : null}
      </tbody>
    </table>
  );
}
