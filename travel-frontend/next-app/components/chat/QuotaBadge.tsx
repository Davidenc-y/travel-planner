'use client';
// CS-C3：用户 token 配额条（数据 GET /api/v1/users/me/usage-quota；挂载于输入区；
// enabled=false 或读取失败=静默隐藏；挂载时与每轮 done 后刷新）
import { useCallback, useEffect, useState } from 'react';
import { fetchUsageQuota } from '@/lib/api/user';
import { POLL_MS } from '@/lib/constants';

export function QuotaBadge({ refreshKey }: { refreshKey: number }) {
  const [quota, setQuota] = useState<Awaited<ReturnType<typeof fetchUsageQuota>> | null>(null);
  const load = useCallback(() => {
    fetchUsageQuota().then((q) => { if (q?.enabled) setQuota(q); }).catch(() => setQuota(null));
  }, []);
  useEffect(() => { load(); }, [load, refreshKey]);
  // 修订⑫c：60s 兜底轮询（refreshKey proxy 之外的独立触发路；卸载清除）
  // CX-D2：页面隐藏时跳过本轮（不发请求；恢复可见后的下一跳继续）
  useEffect(() => {
    const t = setInterval(() => { if (!document.hidden) load(); }, POLL_MS.quotaBadge);
    return () => clearInterval(t);
  }, [load]);
  if (!quota) return null;
  const fmt = (n: number) => (n >= 10000 ? `${(n / 10000).toFixed(1)}万` : String(n));
  const pct = (u: number, l: number) => (l > 0 ? Math.min(100, Math.round((u / l) * 100)) : 0);
  return (
    <div className="flex items-center gap-2 whitespace-nowrap shrink-0 text-[10px] text-gray-400" data-testid="quota-badge">
      <span>小时 {fmt(quota.hourlyUsed)}/{fmt(quota.hourlyLimit)}</span>
      <span>今日 {fmt(quota.dailyUsed)}/{fmt(quota.dailyLimit)}</span>
      {(pct(quota.hourlyUsed, quota.hourlyLimit) >= 80 || pct(quota.dailyUsed, quota.dailyLimit) >= 80)
        && <span className="text-amber-500">额度即将用尽</span>}
    </div>
  );
}
