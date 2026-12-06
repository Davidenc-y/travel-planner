// E-5c（20260918）：可靠性看板新增两卡（数据质量/轮次耗时）——纯展示组件，
// 数据获取走页面层 useApiQuery（复用 FE-P3.1 模式）；无图表依赖（recharts 保持
// charts.tsx 动态加载口径），shared 88.1 kB 零增幅。

import { useConfirm } from '@/components/ui/confirm-dialog';
import { formatTokenCount } from '@/lib/usage-format';
import { consistencyText, type ConsistencyCheckInfo } from '@/lib/admin-consistency';
import { formatClockTime } from '@/lib/time-format';
import { SimpleTable } from '@/components/ui/simple-table';
import { fmtMs } from '@/lib/format';

export interface EtlOutboxInfo {
  unconsumed?: number;
  total?: number;
}

export interface WritebackStreamInfo {
  key?: string;
  group?: string;
  length?: number | null;
  pending?: number | null;
  deadLetterPolicy?: string;
  error?: string;
}

export interface DataQualityPayload {
  etlOutbox?: EtlOutboxInfo;
  writebackStream?: WritebackStreamInfo;
  /** CV-B5 起为对账对象（早期为字符串；两形态兼容，经 consistencyText 渲染） */
  consistencyCheck?: string | ConsistencyCheckInfo;
  /** AZ-3：rabbit writeback 队列深度（type!=rabbit 或异常时 null/缺失=fail-open） */
  rabbitWriteback?: { mainDepth?: number; dlqDepth?: number; consumers?: number } | null;
}

export interface TurnLatencyModelStat {
  model: string;
  count: number;
  avgMs: number;
  p50Ms: number;
  p95Ms: number;
}

export interface TurnLatencyPayload {
  windowDays?: number;
  totalTurns?: number;
  byModel?: TurnLatencyModelStat[];
  topSlow?: Record<string, unknown>[];
}

export function DataQualityCard({ payload, error, onRetry }: {
  payload: DataQualityPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  const etl = payload?.etlOutbox;
  const stream = payload?.writebackStream;
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="数据质量">
      <h2 className="mb-3 text-sm font-medium">数据质量（E-5a）</h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      <div className="grid gap-3 sm:grid-cols-2">
        <div className="rounded-lg bg-surface-2 p-3">
          <p className="text-xs text-ink-faint">ETL outbox 未消费</p>
          <p className="text-lg font-semibold">
            {etl?.unconsumed ?? '—'}
            <span className="text-xs text-ink-faint"> / {etl?.total ?? '—'}</span>
          </p>
        </div>
        <div className="rounded-lg bg-surface-2 p-3">
          <p className="text-xs text-ink-faint">writeback 待处理（PEL）</p>
          <p className="text-lg font-semibold">
            {stream?.pending ?? '—'}
            <span className="text-xs text-ink-faint"> / 长度 {stream?.length ?? '—'}</span>
          </p>
        </div>
      </div>
      <p className="mt-2 text-xs text-ink-faint">
        死信口径：{stream?.deadLetterPolicy ?? '—'}；三端对账：{consistencyText(payload?.consistencyCheck)}
      </p>
      {payload?.rabbitWriteback ? (
        <p className="mt-2 text-xs text-ink-faint">
          Rabbit 主队列 {String(payload.rabbitWriteback.mainDepth ?? '—')} 条 · 死信 {String(payload.rabbitWriteback.dlqDepth ?? '—')} 条 · 消费者 {String(payload.rabbitWriteback.consumers ?? '—')}
        </p>
      ) : null}
    </section>
  );
}

export function TurnLatencyCard({ payload, error, onRetry }: {
  payload: TurnLatencyPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  const models = payload?.byModel ?? [];
  const topSlow = payload?.topSlow ?? [];
  return (
    <section
      className="rounded-xl border border-line bg-surface p-4"
      aria-label="轮次耗时"
    >
      <h2 className="mb-3 text-sm font-medium">
        轮次耗时（E-5b，近 {payload?.windowDays ?? 7} 天，共 {payload?.totalTurns ?? 0} 轮）
      </h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      {/* CX-D5b：手写表格收敛 SimpleTable（compact 族） */}
      {models.length > 0 ? (
        <SimpleTable
          variant="compact"
          rows={models}
          rowKey={(m) => m.model}
          columns={[
            { key: 'model', header: '模型' },
            { key: 'count', header: '轮次', headerClassName: 'text-right', className: 'text-right' },
            { key: 'avg', header: '平均', headerClassName: 'text-right', className: 'text-right', render: (m) => fmtMs(m.avgMs) },
            { key: 'p50', header: 'P50', headerClassName: 'text-right', className: 'text-right', render: (m) => fmtMs(m.p50Ms) },
            { key: 'p95', header: 'P95', headerClassName: 'text-right', className: 'text-right font-medium', render: (m) => fmtMs(m.p95Ms) },
          ]}
        />
      ) : (
        <p className="py-6 text-center text-sm text-ink-faint">暂无轮次数据</p>
      )}
      {topSlow.length > 0 && (
        <p className="mt-3 text-xs text-ink-faint">
          最慢轮次：
          {topSlow
            .map((r, i) => `#${i + 1} ${String(r.modelName ?? r.model ?? '?')} ${fmtMs(Number(r.durationMs ?? 0))}`)
            .join(' · ')}
        </p>
      )}
    </section>
  );
}




// ==================== S-B8：latency-spans 看板卡 ====================

export interface LatencySpansPayload {
  days?: number;
  samples?: number;
  ttft?: { count?: number; p50?: number; p95?: number };
  routing?: { total?: number; counts?: Record<string, number> };
  hedge?: { decided?: number; wins?: number; winRate?: number };
  stages?: Record<string, { count?: number; p50?: number; p95?: number }>;
}

export function LatencySpansCard({ payload, error, onRetry }: {
  payload: LatencySpansPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  const ttft = payload?.ttft;
  const routing = payload?.routing;
  const hedge = payload?.hedge;
  const stages = payload?.stages ?? {};
  const stageNames = Object.keys(stages);
  const fmt = (v?: number) => (v == null ? '—' : fmtMs(v));
  return (
    <section
      className="rounded-xl border border-line bg-surface p-4"
      aria-label="延迟分段"
    >
      <h2 className="mb-3 text-sm font-medium">
        延迟分段（S-B8，近 {payload?.days ?? 7} 天，共 {payload?.samples ?? 0} 样本）
      </h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      <div className="grid gap-3 sm:grid-cols-3">
        <div className="rounded-lg bg-surface-2 p-3">
          <p className="text-xs text-ink-faint">首 token P50 / P95</p>
          <p className="text-lg font-semibold">
            {fmt(ttft?.p50)} <span className="text-xs text-ink-faint">/ {fmt(ttft?.p95)}</span>
          </p>
        </div>
        <div className="rounded-lg bg-surface-2 p-3">
          <p className="text-xs text-ink-faint">对冲胜出率</p>
          <p className="text-lg font-semibold">
            {hedge?.winRate == null ? '—' : `${(hedge.winRate * 100).toFixed(1)}%`}
            <span className="text-xs text-ink-faint"> / 决策 {hedge?.decided ?? 0}</span>
          </p>
        </div>
        <div className="rounded-lg bg-surface-2 p-3">
          <p className="text-xs text-ink-faint">路由层分布</p>
          <p className="text-sm">
            {routing?.total
              ? Object.entries(routing.counts ?? {})
                  .map(([k, v]) => `${k} ${v}`)
                  .join(' · ')
              : '—'}
          </p>
        </div>
      </div>
      {/* CX-D5b：手写表格收敛 SimpleTable（compact 族） */}
      {stageNames.length > 0 ? (
        <SimpleTable
          variant="compact"
          className="mt-3"
          rows={stageNames}
          rowKey={(name) => name}
          columns={[
            { key: 'name', header: '检索段', render: (name) => name },
            { key: 'count', header: '样本', headerClassName: 'text-right', className: 'text-right', render: (name) => (stages[name] ?? {}).count ?? 0 },
            { key: 'p50', header: 'P50', headerClassName: 'text-right', className: 'text-right', render: (name) => fmt((stages[name] ?? {}).p50) },
            { key: 'p95', header: 'P95', headerClassName: 'text-right', className: 'text-right font-medium', render: (name) => fmt((stages[name] ?? {}).p95) },
          ]}
        />
      ) : (
        <p className="mt-3 py-4 text-center text-sm text-ink-faint">暂无分段数据</p>
      )}
    </section>
  );
}


// ==================== AY-1：既有四端点观测面补全（RK-13 / MM-6 / AL-3） ====================

export interface RagQualityPayload {
  days?: string[];
  metrics?: Record<string, number[]>;
  totals?: Record<string, number>;
}

const RAG_QUALITY_METRICS: Array<{ key: string; label: string }> = [
  { key: 'abstain', label: '弃答' },
  { key: 'lowconf', label: '低信' },
  { key: 'degraded', label: '降级' },
  { key: 'hallucflag', label: '幻觉标记' },
];

export function RagQualityCard({ payload, error, onRetry }: {
  payload: RagQualityPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="RAG 质量">
      <h2 className="mb-3 text-sm font-medium">RAG 质量（RK-13，近 7 日）</h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      <div className="grid gap-3 sm:grid-cols-4">
        {RAG_QUALITY_METRICS.map((m) => (
          <div key={m.key} className="rounded-lg bg-surface-2 p-3">
            <p className="text-xs text-ink-faint">{m.label}</p>
            <p className="text-lg font-semibold">{payload?.totals?.[m.key] ?? 0}</p>
          </div>
        ))}
      </div>
    </section>
  );
}

export function GrayReleaseCard({ payload, error, onRetry, onToggle }: {
  payload: Record<string, boolean> | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
  /** P0-AY⑴：确认弹窗通过后由卡片回调；切换请求与业务码 toast 归页面 handler */
  onToggle?: (key: string, next: boolean) => void;
}) {
  const confirm = useConfirm();
  // AY 审计直修：快照含 overrides 元数据键（值=覆盖表对象非布尔），过滤防渲染成假灰度行
  const entries = Object.entries(payload ?? {}).filter(([k, v]) => k !== 'overrides' && typeof v === 'boolean');
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="灰度发布">
      <h2 className="mb-3 text-sm font-medium">灰度发布（MM-6）</h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      {entries.length > 0 ? (
        <div className="space-y-2">
          {entries.map(([key, on]) => {
            const next = !on;
            return (
              <div key={key} className="flex items-center justify-between gap-2 text-sm">
                <span className="truncate font-mono text-xs">{key}</span>
                <div className="flex shrink-0 items-center gap-2">
                  <span
                    className={`rounded-full px-2 py-0.5 text-xs ${
                      on ? 'bg-emerald-100 text-emerald-700' : 'bg-slate-200 text-slate-600'
                    }`}
                  >
                    {on ? '开' : '关'}
                  </span>
                  <button
                    type="button"
                    disabled={!onToggle}
                    onClick={async () => {
                      const ok = await confirm({
                        title: `切换灰度键 ${key} → ${next ? '开' : '关'}？内存覆盖，重启失效`,
                        confirmText: '切换',
                      });
                      if (!ok) return;
                      onToggle?.(key, next);
                    }}
                    className="rounded-lg border border-line px-2 py-1 text-xs hover:bg-surface-2 disabled:opacity-40"
                  >
                    切换
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      ) : (
        <p className="py-6 text-center text-sm text-ink-faint">暂无灰度键</p>
      )}
      <p className="mt-2 text-xs text-ink-faint">
        切换为内存覆盖（重启失效）；动态写默认关闭（40501=人工闸门，提示文案原样透出）。
      </p>
    </section>
  );
}

export interface EventConsumerRow {
  channel?: string;
  consumerKey?: string;
  key?: string;
  grayKey?: string;
  running?: boolean;
  lastConsumeAt?: number | string | null;
  consumeCount?: number;
  rejectCount?: number;
}

function formatConsumerTime(v?: number | string | null): string {
  if (v == null || v === '' || v === 0) return '—';
  if (typeof v === 'number') {
    return formatClockTime(new Date(v).toISOString()) || '—';
  }
  const n = Number(v);
  if (Number.isFinite(n) && n > 0) {
    return formatClockTime(new Date(n).toISOString()) || '—';
  }
  return formatClockTime(v) || v;
}

export type EventConsumersPayload = EventConsumerRow[];

export function EventConsumersCard({ payload, error, onRetry }: {
  payload: EventConsumersPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  const rows = payload ?? [];
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="事件消费者">
      <h2 className="mb-3 text-sm font-medium">事件消费者（AL-3）</h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      {/* CX-D5b：手写表格收敛 SimpleTable（compact 族） */}
      {rows.length > 0 ? (
        <SimpleTable
          variant="compact"
          rows={rows}
          rowKey={(r, i) => `${r.channel ?? ''}:${r.consumerKey ?? r.key ?? '—'}:${i}`}
          columns={[
            { key: 'channel', header: '通道', render: (r) => r.channel ?? '—' },
            { key: 'key', header: '键', render: (r) => r.consumerKey ?? r.key ?? '—' },
            { key: 'running', header: '运行态', render: (r) => (r.running ? '运行中' : '已停止') },
            { key: 'last', header: '最近消费', render: (r) => formatConsumerTime(r.lastConsumeAt) },
            { key: 'consume', header: '消费数', headerClassName: 'text-right', className: 'text-right', render: (r) => r.consumeCount ?? 0 },
            { key: 'reject', header: '拒绝数', headerClassName: 'text-right', className: 'text-right', render: (r) => r.rejectCount ?? 0 },
          ]}
        />
      ) : (
        <p className="py-6 text-center text-sm text-ink-faint">暂无消费者注册</p>
      )}
    </section>
  );
}

// ==================== AY-3：LLM 预算水位卡（消费 AY-2 /budget；P0-AY⑶ 零图表库） ====================

export interface BudgetPayload {
  dailyUsed?: number;
  hourlyUsed?: number;
  dailyLimit?: number;
  hourlyLimit?: number;
  enabled?: boolean;
  dayKey?: string;
  hourKey?: string;
  degraded?: boolean;
  /** CX-B4（B-2）：分账三小项（日/时各一组；纯展示） */
  estimatedTokens?: number;
  estimatedTokensHour?: number;
  estimatedCalls?: number;
  estimatedCallsHour?: number;
  cancelledCalls?: number;
  cancelledCallsHour?: number;
  scopeNote?: string;
}

/** 复用配额卡 ratio 风格（page.tsx 同款口径）：宽度 min(100, used/limit*100)，>80% 红 */
function budgetRatio(used: number, limit: number): number {
  return limit > 0 ? Math.min(100, Math.round((used / limit) * 100)) : 0;
}

function BudgetBar({ label, used, limit }: { label: string; used: number; limit: number }) {
  const p = budgetRatio(used, limit);
  return (
    <div className="flex items-center gap-2 text-xs text-ink-faint">
      <span className="w-8">{label}</span>
      <div className="h-2 flex-1 overflow-hidden rounded-full bg-slate-200">
        <div className={`h-full ${p > 80 ? 'bg-red-500' : 'bg-sky-400'}`} style={{ width: `${p}%` }} />
      </div>
      <span className="whitespace-nowrap">
        {formatTokenCount(used)} / {formatTokenCount(limit)} · {p}%
      </span>
    </div>
  );
}

export function BudgetCard({ payload, error, onRetry }: {
  payload: BudgetPayload | null;
  /** AW-6：加载失败态——非空时数值区顶部红色提示+重试（页面红色提示风格族） */
  error?: string | null;
  onRetry?: () => void;
}) {
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="LLM 预算水位">
      <h2 className="mb-3 text-sm font-medium">LLM 预算水位（AY-2）</h2>
      {error ? (
        <div className="mt-1 text-xs text-red-600">
          加载失败：{error}
          {onRetry && (
            <button type="button" onClick={onRetry} className="ml-2 underline">重试</button>
          )}
        </div>
      ) : null}
      <div className="space-y-1">
        <BudgetBar label="日" used={Number(payload?.dailyUsed ?? 0)} limit={Number(payload?.dailyLimit ?? 0)} />
        <BudgetBar label="小时" used={Number(payload?.hourlyUsed ?? 0)} limit={Number(payload?.hourlyLimit ?? 0)} />
      </div>
      {/* CX-B4（B-2）：分账三小项（估值/取消；纯展示无逻辑） */}
      <div className="mt-2 text-xs text-ink-faint" data-testid="budget-subledger">
        <span>估值 tokens：{payload?.estimatedTokens ?? 0}</span>
        <span className="ml-3">估值次数：{payload?.estimatedCalls ?? 0}</span>
        <span className="ml-3">取消终止：{payload?.cancelledCalls ?? 0}</span>
      </div>
      {payload?.scopeNote ? (
        <p className="mt-2 text-xs text-ink-faint">{payload.scopeNote}</p>
      ) : null}
      {payload?.degraded && (
        <p className="mt-2 text-xs text-red-600">Redis 读取失败，水位不可用（fail-open）</p>
      )}
      {payload?.enabled === false && (
        <p className="mt-2 text-xs text-ink-faint">预算护栏未启用</p>
      )}
    </section>
  );
}

// CX-C8：结构化查询 shadow 量具只读卡（纯展示；加载失败静默不阻断看板）。
// 数据=GET /api/v1/admin/reliability/structquery：today=当日、week=近 7 日逐日求和；
// 每 kind 的 total/ok/fallback/okRate/overlapRate/avgCostMs（比率为 "0.xxxx" 或 "N/A"）。
export interface StructQueryKindView {
  total: number;
  ok: number;
  fallback: number;
  okRate: string;
  overlapRate: string;
  avgCostMs: number;
}

export type StructQueryShadowPayload = Record<string, StructQueryKindView>;

const STRUCT_QUERY_KINDS: { key: string; label: string }[] = [
  { key: 'AGGREGATE', label: '聚合' },
  { key: 'ORDERED_LIST', label: '有序列表' },
  { key: 'COMPLETE_LIST', label: '完整列表' },
  { key: 'TRUNCATED_LIST', label: '截断列表' },
  { key: 'UNAVAILABLE', label: '取数失败' },
  { key: 'ALL', label: 'shadow 合计' },
  { key: 'ENFORCE', label: 'enforce 探针' },
];

export function StructQueryShadowCard({ payload, error }: {
  payload: { today: StructQueryShadowPayload; week: StructQueryShadowPayload } | null;
  error?: string | null;
}) {
  if (error) return null; // 只读量具：加载失败静默（不阻断看板）
  return (
    <section className="rounded-xl border border-line bg-surface p-4" aria-label="结构化查询 shadow 量具">
      <h2 className="mb-3 text-sm font-medium">结构化查询 shadow 量具（CX-C8）</h2>
      <div className="overflow-x-auto">
        <table className="w-full text-xs" data-testid="structquery-shadow-table">
          <thead>
            <tr>
              <th className="text-left">kind</th>
              <th className="text-right">今日 total</th>
              <th className="text-right">今日 okRate</th>
              <th className="text-right">近7日 total</th>
              <th className="text-right">近7日 fallback</th>
              <th className="text-right">近7日 overlapRate</th>
              <th className="text-right">近7日 avgCostMs</th>
            </tr>
          </thead>
          <tbody>
            {STRUCT_QUERY_KINDS.map(({ key, label }) => {
              const t = payload?.today?.[key];
              const w = payload?.week?.[key];
              return (
                <tr key={key}>
                  <td>{label}</td>
                  <td className="text-right">{t?.total ?? 0}</td>
                  <td className="text-right">{t?.okRate ?? 'N/A'}</td>
                  <td className="text-right">{w?.total ?? 0}</td>
                  <td className="text-right">{w?.fallback ?? 0}</td>
                  <td className="text-right">{w?.overlapRate ?? 'N/A'}</td>
                  <td className="text-right">{w?.avgCostMs ?? 0}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </section>
  );
}
