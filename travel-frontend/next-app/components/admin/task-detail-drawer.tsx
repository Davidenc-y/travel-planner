// CW-D4：任务技术细节折叠视图（<details> 折叠 sanitizeDetail(task.error)；失败面才显示）。
import { sanitizeDetail } from '@/lib/admin-task-presentation';

export function TaskDetailDrawer({ error, errorCode }: { error?: string | null; errorCode?: string | null }) {
  if (!error && !errorCode) return null;
  return (
    <details className="mt-2 text-xs text-ink-secondary">
      <summary className="cursor-pointer select-none">查看详情（技术）</summary>
      <pre className="mt-1 whitespace-pre-wrap break-all rounded bg-surface-2 p-2">
        {sanitizeDetail(error ?? errorCode ?? '')}
      </pre>
    </details>
  );
}
