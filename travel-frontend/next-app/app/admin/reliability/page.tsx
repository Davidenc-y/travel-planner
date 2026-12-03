'use client';

import { useEffect, useState } from 'react';
import dynamic from 'next/dynamic';
import { toast } from 'sonner';
import { adminApi, getErrorMessage } from '@/lib/api';
import { useAuth } from '@/lib/auth-context';
import { usePermission } from '@/lib/use-permission';
import { useApiQuery } from '@/lib/use-api-query';
import { formatTokenCount } from '@/lib/usage-format';
import {
  BudgetCard,
  DataQualityCard,
  EventConsumersCard,
  GrayReleaseCard,
  LatencySpansCard,
  RagQualityCard,
  TurnLatencyCard,
  type BudgetPayload,
  type DataQualityPayload,
  type EventConsumersPayload,
  type LatencySpansPayload,
  type RagQualityPayload,
  type TurnLatencyPayload,
} from './cards';

// M27（S6）：recharts ~222KB 按需加载（降 /admin/reliability First Load JS；仅访问时拉取）
const ReliabilityCharts = dynamic(() => import('./charts'), {
  ssr: false,
  loading: () => <div className="h-64 animate-pulse rounded-xl bg-surface-2" />,
});

interface ModelRow {
  model: string;
  statuses: Record<string, number>;
  total: number;
}

// CV-H8a slice three: non-model calls bucket row (backend nonModelCalls)
interface NonModelRow {
  model: string;
  statuses: Record<string, number>;
  total: number;
}

interface NodeRow {
  node: string;
  count: number;
}

interface TrendPoint {
  date: string;
  tokens: number;
  traces: number;
}

interface DurationRow {
  model: string;
  count: number;
  avgDurationMs: number;
  p50DurationMs: number;
  p95DurationMs: number;
  maxDurationMs: number;
}

interface QuotaRow {
  api: string;
  dayUsed: number;
  dayLimit: number;
  monthUsed: number;
  monthLimit: number;
}

/**
 * M11-3 + M14-1c：可靠性看板（后端白名单门控；含 token 趋势/模型耗时/地图配额水位）。
 */
export default function ReliabilityPage() {
  const { isAuthenticated, isAdmin, mounted } = useAuth();
  const [days, setDays] = useState(7);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [stats, setStats] = useState<Record<string, unknown> | null>(null);

  useEffect(() => {
    if (!mounted || !isAuthenticated || !isAdmin) return;
    setLoading(true);
    setError('');
    adminApi.reliabilityStats(days)
      .then((res) => {
        const d = res.data.data;
        if (!d) throw new Error('空响应');
        setStats(d);
      })
      .catch((err: unknown) => setError(getErrorMessage(err)))
      .finally(() => setLoading(false));
  }, [days, isAuthenticated, isAdmin, mounted]);

  const modelRows = (stats?.modelDistribution as ModelRow[] | undefined) ?? [];
  // CV-H8a slice three: non-model bucket (rendered as a separator row; hidden when absent or total=0)
  const nonModel = (stats?.nonModelCalls as NonModelRow | undefined) ?? undefined;
  const nodeRows = (stats?.topNodes as NodeRow[] | undefined) ?? [];
  const trendData = (stats?.tokenDailyTrend as TrendPoint[] | undefined) ?? [];
  const durationRows = (stats?.modelDuration as DurationRow[] | undefined) ?? [];
  const quotaRows = (stats?.mapQuota as QuotaRow[] | undefined) ?? [];
  // M27（S5/E3 观测支撑）：焦点分布（focusDistribution 为 {DETOUR, MAINLINE} 计数）
  const focusRows = (stats?.focusDistribution as Record<string, number> | undefined) ?? {};
  const barData = modelRows.map((r) => ({
    name: r.model,
    total: r.total,
  }));
  const trendBarData = trendData.map((r) => ({
    name: r.date.slice(5),
    tokens: r.tokens,
  }));
  const tokenTotal = Number(stats?.tokensTotal ?? 0);

  // E-5c：两卡数据（useApiQuery 跨挂载缓存；enabled=false 防非管理员/未挂载发起请求；
  // hooks 须无条件调用，故置于早退守卫之前）
  const adminQueryEnabled = Boolean(mounted && isAuthenticated && isAdmin);
  const dataQuality = useApiQuery<DataQualityPayload>(
    () => adminApi.dataQuality().then((res) => res.data.data as DataQualityPayload),
    [adminQueryEnabled],
    { enabled: adminQueryEnabled, cacheKey: 'admin:data-quality' },
  );
  const turnLatency = useApiQuery<TurnLatencyPayload>(
    () => adminApi.turnLatency(days).then((res) => res.data.data as TurnLatencyPayload),
    [adminQueryEnabled, days],
    { enabled: adminQueryEnabled, cacheKey: `admin:turn-latency:${days}` },
  );
  // S-B8：latency-spans 聚合（同 FE-P3.1 模式；卡片零图表依赖，shared 红线不受影响）
  const latencySpans = useApiQuery<LatencySpansPayload>(
    () => adminApi.latencySpans(days).then((res) => res.data.data as LatencySpansPayload),
    [adminQueryEnabled, days],
    { enabled: adminQueryEnabled, cacheKey: `admin:latency-spans:${days}` },
  );

  // AY-1：消费后端既有四端点中其余三个（P0-AY⑷：fetcher 统一带业务码守卫，
  // 使 AW-6 error 态对 HTTP 200 业务码失败真实生效）
  const ragQuality = useApiQuery<RagQualityPayload>(
    () =>
      adminApi.ragQuality().then((res) => {
        if (res.data.code !== 200) throw new Error(res.data.message || '加载失败');
        return res.data.data as RagQualityPayload;
      }),
    [adminQueryEnabled],
    { enabled: adminQueryEnabled, cacheKey: 'admin:rag-quality', staleMs: 30_000 },
  );
  const graySnapshot = useApiQuery<Record<string, boolean>>(
    () =>
      adminApi.graySnapshot().then((res) => {
        if (res.data.code !== 200) throw new Error(res.data.message || '加载失败');
        return res.data.data as Record<string, boolean>;
      }),
    [adminQueryEnabled],
    { enabled: adminQueryEnabled, cacheKey: 'admin:gray-snapshot', staleMs: 30_000 },
  );
  const eventConsumers = useApiQuery<EventConsumersPayload>(
    () =>
      adminApi.eventConsumers().then((res) => {
        if (res.data.code !== 200) throw new Error(res.data.message || '加载失败');
        return res.data.data as EventConsumersPayload;
      }),
    [adminQueryEnabled],
    { enabled: adminQueryEnabled, cacheKey: 'admin:event-consumers', staleMs: 30_000 },
  );
  // AY-3：预算水位（消费 AY-2 /budget；同 P0-AY⑷ 业务码守卫口径）
  const budget = useApiQuery<BudgetPayload>(
    () =>
      adminApi.budget().then((res) => {
        if (res.data.code !== 200) throw new Error(res.data.message || '加载失败');
        return res.data.data as BudgetPayload;
      }),
    [adminQueryEnabled],
    { enabled: adminQueryEnabled, cacheKey: 'admin:budget', staleMs: 30_000 },
  );

  // AY-1/P0-AY⑴：灰度切换 handler——确认弹窗在 GrayReleaseCard 内；此处手动检查业务码，
  // 40501（动态写未启用）/40001（未知键）文案由后端 message 原样透出（禁吞禁重试），
  // 仅 code===200 才 refetch snapshot（先例=chat-page-content.tsx:409-410）
  const handleGrayToggle = (key: string, next: boolean) => {
    adminApi
      .grayOverride(key, next)
      .then((res) => {
        if (res.data.code !== 200) {
          toast.error(res.data.message || '切换失败');
          return;
        }
        toast.success('灰度键已切换');
        graySnapshot.refetch();
      })
      .catch((err: unknown) => toast.error(getErrorMessage(err)));
  };
  // CW-D7：gray:write 判定（permissions 空=回退 isAdmin 旧行为）
  const { can: _canPerm } = usePermission();
  const canGrayWrite = _canPerm('gray:write');

  // CV-D6a：守卫退役（app/admin/layout.tsx RequireAdmin 壳承担；页面不再内联防御）
  return (
    <div className="mx-auto max-w-6xl px-4 py-8 space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-xl font-semibold">可靠性看板</h1>
          <p className="text-sm text-ink-faint">
            t_agent_trace 聚合：grounding / retention / token 成本 / 模型耗时 / 地图配额
          </p>
        </div>
        <select
          aria-label="时间范围"
          value={days}
          onChange={(e) => setDays(Number(e.target.value))}
          className="rounded-lg border border-line bg-surface px-3 py-2 text-sm"
        >
          <option value={7}>近 7 天</option>
          <option value={30}>近 30 天</option>
        </select>
      </div>

      {loading && <div className="text-sm text-ink-faint">加载中…</div>}
      {error && <div className="rounded-lg border border-red-300 p-4 text-sm text-red-600">{error}</div>}
      {!loading && !error && stats && (
        <>
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
            <Metric label="Trace 总数" value={String(stats.traceTotal ?? 0)} />
            <Metric label="Grounding 均值" value={fmt(stats.groundingRate)} />
            <Metric label="Retention 均值" value={fmt(stats.retentionRate)} />
            <Metric label="Degraded 次数" value={String(stats.degraded ?? 0)} />
            <Metric label="Token 总量" value={formatTokenCount(tokenTotal)} />
          </div>

          {/* M27（S5/E3 观测支撑）：焦点隔离观测卡（三闸门开启前的达标量化） */}
          <section className="rounded-xl border border-line bg-surface p-4">
            <h2 className="mb-3 text-sm font-medium">焦点隔离观测（E3 观测期）</h2>
            <div className="grid gap-3 sm:grid-cols-3">
              <div className="rounded-lg bg-surface-2 p-3">
                <p className="text-xs text-ink-faint">DETOUR 样本（门槛 ≥30）</p>
                <p className="text-lg font-semibold">{focusRows.DETOUR ?? 0}</p>
              </div>
              <div className="rounded-lg bg-surface-2 p-3">
                <p className="text-xs text-ink-faint">主线样本（MAINLINE）</p>
                <p className="text-lg font-semibold">{focusRows.MAINLINE ?? 0}</p>
              </div>
              <div className="rounded-lg bg-surface-2 p-3">
                <p className="text-xs text-ink-faint">隔离生效次数（开关开启后）</p>
                <p className="text-lg font-semibold">{String(stats.detourIsolated ?? 0)}</p>
              </div>
            </div>
            <p className="mt-2 text-xs text-ink-faint">
              判定来自 t_agent_trace.callPath 的 focus=/detourSkip= 标记；达标核对
              （误判率/严重误伤）用 scripts/regression/check_e3_observation.py 人工标注后计算。
            </p>
          </section>

          <ReliabilityCharts trendBarData={trendBarData} barData={barData} />

          <div className="grid gap-4 lg:grid-cols-2">
            <section className="rounded-xl border border-line bg-surface p-4">
              <h2 className="mb-3 text-sm font-medium">模型 × 状态</h2>
              <table className="w-full text-sm">
                <thead>
                  <tr className="text-left text-ink-faint">
                    <th className="py-1">模型</th>
                    <th className="py-1">状态分布</th>
                    <th className="py-1 text-right">合计</th>
                  </tr>
                </thead>
                <tbody>
                  {modelRows.map((r) => (
                    <tr key={r.model} className="border-t border-line">
                      <td className="py-1.5">{r.model}</td>
                      <td className="py-1.5">
                        {Object.entries(r.statuses).map(([s, n]) => `${s}:${n}`).join(' · ')}
                      </td>
                      <td className="py-1.5 text-right">{r.total}</td>
                    </tr>
                  ))}
                  {/* CV-H8a slice three: non-model bucket separator row (hidden when absent or total=0) */}
                  {nonModel && nonModel.total > 0 && (
                    <tr className="border-t border-line text-ink-faint">
                      <td className="py-1.5">{nonModel.model}</td>
                      <td className="py-1.5">
                        {Object.entries(nonModel.statuses).map(([s, n]) => `${s}:${n}`).join(' · ')}
                      </td>
                      <td className="py-1.5 text-right">{nonModel.total}</td>
                    </tr>
                  )}
                </tbody>
              </table>
            </section>

            <section className="rounded-xl border border-line bg-surface p-4">
              <h2 className="mb-3 text-sm font-medium">节点执行 Top5（M9-3c 观测）</h2>
              <table className="w-full text-sm">
                <thead>
                  <tr className="text-left text-ink-faint">
                    <th className="py-1">节点</th>
                    <th className="py-1 text-right">次数</th>
                  </tr>
                </thead>
                <tbody>
                  {nodeRows.map((r) => (
                    <tr key={r.node} className="border-t border-line">
                      <td className="py-1.5">{r.node}</td>
                      <td className="py-1.5 text-right">{r.count}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </section>
          </div>

          <div className="grid gap-4 lg:grid-cols-2">
            <section className="rounded-xl border border-line bg-surface p-4">
              <h2 className="mb-3 text-sm font-medium">模型 × 耗时（M14-1c）</h2>
              {durationRows.length > 0 ? (
                <table className="w-full text-sm">
                  <thead>
                    <tr className="text-left text-ink-faint">
                      <th className="py-1">模型</th>
                      <th className="py-1 text-right">次数</th>
                      <th className="py-1 text-right">平均</th>
                      <th className="py-1 text-right">P50</th>
                      <th className="py-1 text-right">P95</th>
                      <th className="py-1 text-right">最大</th>
                    </tr>
                  </thead>
                  <tbody>
                    {durationRows.map((r) => (
                      <tr key={r.model} className="border-t border-line">
                        <td className="py-1.5">{r.model}</td>
                        <td className="py-1.5 text-right">{r.count}</td>
                        <td className="py-1.5 text-right">{fmtMs(r.avgDurationMs)}</td>
                        <td className="py-1.5 text-right">{fmtMs(r.p50DurationMs)}</td>
                        <td className="py-1.5 text-right">{fmtMs(r.p95DurationMs)}</td>
                        <td className="py-1.5 text-right">{fmtMs(r.maxDurationMs)}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              ) : (
                <p className="py-6 text-center text-sm text-ink-faint">暂无耗时数据</p>
              )}
            </section>

            <section className="rounded-xl border border-line bg-surface p-4">
              <h2 className="mb-3 text-sm font-medium">高德配额水位（M14-1c）</h2>
              {quotaRows.length > 0 ? (
                quotaRows.map((r) => {
                  const dayRatio = ratio(r.dayUsed, r.dayLimit);
                  const monthRatio = ratio(r.monthUsed, r.monthLimit);
                  return (
                    <div key={r.api} className="mb-4 last:mb-0">
                      <div className="mb-1 flex items-center justify-between text-sm">
                        <span className="font-medium">{apiLabel(r.api)}</span>
                        <span className="text-ink-faint">
                          日 {r.dayUsed}/{r.dayLimit} · 月 {r.monthUsed}/{r.monthLimit}
                        </span>
                      </div>
                      <div className="space-y-1">
                        <QuotaBar label="日" ratio={dayRatio} color="bg-amber-400" />
                        <QuotaBar label="月" ratio={monthRatio} color="bg-sky-400" />
                      </div>
                    </div>
                  );
                })
              ) : (
                <p className="py-6 text-center text-sm text-ink-faint">暂无配额数据</p>
              )}
              {quotaRows.length > 0 && quotaRows.every((r) => Number(r.dayUsed ?? 0) === 0 && Number(r.monthUsed ?? 0) === 0) && (
                <p className="mt-2 text-xs text-ink-faint">
                  窗口内无地图配额消耗（本地未配置 AMAP_WEB_API_KEY 或未生成过地图路线时不计数）
                </p>
              )}
            </section>
          </div>

          {/* E-5c：数据质量/轮次耗时两卡（useApiQuery 复用 FE-P3.1 模式；卡片本体零图表依赖） */}
          <div className="grid gap-4 lg:grid-cols-2">
            <DataQualityCard payload={dataQuality.data} error={dataQuality.error} onRetry={dataQuality.refetch} />
            <TurnLatencyCard payload={turnLatency.data} error={turnLatency.error} onRetry={turnLatency.refetch} />
            <LatencySpansCard payload={latencySpans.data} error={latencySpans.error} onRetry={latencySpans.refetch} />
          </div>

          {/* AY-1：RAG 质量/灰度发布/事件消费者三卡（消费既有未接线端点；零图表依赖=P0-AY⑶） */}
          <div className="grid gap-4 lg:grid-cols-2">
            <RagQualityCard payload={ragQuality.data} error={ragQuality.error} onRetry={ragQuality.refetch} />
            <GrayReleaseCard
              payload={graySnapshot.data}
              error={graySnapshot.error}
              onRetry={graySnapshot.refetch}
              // CW-D7：gray:write 无权时禁写（onToggle 换 undefined=卡片切只读态；rbac 关=回退 isAdmin）
              onToggle={canGrayWrite ? handleGrayToggle : undefined}
            />
            <EventConsumersCard
              payload={eventConsumers.data}
              error={eventConsumers.error}
              onRetry={eventConsumers.refetch}
            />
            {/* AY-3：预算水位卡入新网格区 */}
            <BudgetCard payload={budget.data} error={budget.error} onRetry={budget.refetch} />
          </div>
        </>
      )}
    </div>
  );
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-xl border border-line bg-surface p-4">
      <div className="text-xs text-ink-faint">{label}</div>
      <div className="mt-1 text-2xl font-semibold">{value}</div>
    </div>
  );
}

function fmt(v: unknown): string {
  // CV-H8a slice three: no-sample (null/undefined) renders a dash instead of a fake 0.0%
  if (v === null || v === undefined) return '\u2014';
  return typeof v === 'number' ? (v * 100).toFixed(1) + '%' : '\u2014';
}

function fmtMs(v: unknown): string {
  const n = Number(v ?? 0);
  return n >= 1000 ? (n / 1000).toFixed(1) + 's' : Math.round(n) + 'ms';
}

function ratio(used: number, limit: number): number {
  return limit > 0 ? Math.min(100, Math.round((used / limit) * 100)) : 0;
}

function apiLabel(api: string): string {
  return api === 'route' ? '路线规划' : api === 'geocode' ? '地理编码' : api;
}

function QuotaBar({ label, ratio: p, color }: { label: string; ratio: number; color: string }) {
  return (
    <div className="flex items-center gap-2 text-xs text-ink-faint">
      <span className="w-4">{label}</span>
      <div className="h-2 flex-1 overflow-hidden rounded-full bg-slate-200">
        <div className={`h-full ${color}`} style={{ width: `${p}%` }} />
      </div>
      <span className="w-10 text-right">{p}%</span>
    </div>
  );
}
