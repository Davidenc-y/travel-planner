'use client';

import { PieChart, Pie, Cell, ResponsiveContainer, Tooltip, Legend } from 'recharts';
import type { BudgetBreakdown, DayPlan } from '@/types';
import { formatTokenCount } from '@/lib/usage-format';

interface BudgetPieProps {
  estimatedCost: number;
  /** B4/M2 方案 A：行程景点门票费用聚合（可选，无数据时退化为整体估算展示） */
  dayPlans?: DayPlan[];
  /** CY-B2：预算消费分项（存在且至少一项>0 时按分项出扇区，优先于门票聚合/单扇区回退） */
  budgetBreakdown?: BudgetBreakdown | null;
}

/** CY-B2：分项扇区固定顺序（门票/餐饮/交通/住宿/其他）。 */
const BREAKDOWN_ITEMS: ReadonlyArray<readonly [string, keyof BudgetBreakdown]> = [
  ['门票', 'ticketCost'],
  ['餐饮', 'mealCost'],
  ['交通', 'transportCost'],
  ['住宿', 'hotelCost'],
  ['其他', 'otherCost'],
];

// C4/F2-3：首色与全站 brand 一致（原 #6366f1）
const COLORS = ['#3b82f6', '#a78bfa', '#34d399', '#fbbf24', '#f87171', '#38bdf8'];

/**
 * B4（front_design 05 M2 方案 A）+ C4/F2：预算构成环形图。
 * 数据源：dayPlans[].attractions[].cost（后端字段已存在，多为可选）；
 * 有门票数据时拆分为「景点门票 / 其他（估算）」，否则退化为整体估算单环；
 * C4/F2：单扇区退化时中心叠加总费用（消除"一色环=渲染错误"的误读），口径标注"估算"。
 */
/** CY-B2：扇区数据构建（纯函数，便于单测）——分项优先、门票聚合次之、单扇区估算兜底。 */
export function buildBudgetSectors(
  estimatedCost: number,
  dayPlans?: DayPlan[],
  budgetBreakdown?: BudgetBreakdown | null,
) {
  const ticketCost = (dayPlans ?? [])
    .flatMap((day) => day.attractions ?? [])
    .reduce((sum, attr) => {
      const cost = Number(attr.cost);
      return Number.isFinite(cost) && cost > 0 ? sum + cost : sum;
    }, 0);

  const hasTickets = ticketCost > 0;
  const rest = Math.max(0, estimatedCost - ticketCost);

  // CY-B2：分项扇区优先——固定顺序取有限且>0 的项；无可用分项=回退既有逻辑
  const breakdownEntries = BREAKDOWN_ITEMS
    .map(([label, key]) => {
      const v = budgetBreakdown?.[key];
      const n = typeof v === 'number' ? v : Number(v);
      return [label, Number.isFinite(n) && n > 0 ? n : 0] as const;
    })
    .filter(([, n]) => n > 0);
  const hasBreakdown = budgetBreakdown != null && breakdownEntries.length > 0;

  const sectors = hasBreakdown
    ? breakdownEntries.map(([label, n]) => ({ name: `${label} ¥${n.toLocaleString()}`, value: n }))
    : hasTickets
      ? [
          { name: `景点门票 ¥${ticketCost.toLocaleString()}`, value: ticketCost },
          { name: `其他（估算） ¥${rest.toLocaleString()}`, value: rest },
        ].filter((d) => d.value > 0)
      : [{ name: `估算费用 ¥${estimatedCost.toLocaleString()}`, value: estimatedCost }];

  // CY-B2：环心总额优先分项 totalCost；分项合计与总额都是有限数且相差>0.005 时如实披露
  const totalFromBreakdown = budgetBreakdown?.totalCost;
  const totalUsable = typeof totalFromBreakdown === 'number' && Number.isFinite(totalFromBreakdown);
  const centerTotal = totalUsable && totalFromBreakdown > 0 ? totalFromBreakdown : estimatedCost;
  const breakdownSum = breakdownEntries.reduce((s, [, n]) => s + n, 0);
  const mismatch = hasBreakdown && totalUsable
    && Math.abs(breakdownSum - (totalFromBreakdown as number)) > 0.005;

  return { sectors, centerTotal, mismatch, breakdownSum, totalFromBreakdown };
}

export function BudgetPie({ estimatedCost, dayPlans, budgetBreakdown }: BudgetPieProps) {
  const { sectors: data, centerTotal, mismatch, breakdownSum, totalFromBreakdown } =
    buildBudgetSectors(estimatedCost, dayPlans, budgetBreakdown);
  const ticketCost = (dayPlans ?? [])
    .flatMap((day) => day.attractions ?? [])
    .reduce((sum, attr) => {
      const cost = Number(attr.cost);
      return Number.isFinite(cost) && cost > 0 ? sum + cost : sum;
    }, 0);
  const hasTickets = ticketCost > 0;

  return (
    <div className="h-56 w-full">
      <div className="relative h-full w-full">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie data={data} dataKey="value" nameKey="name" cx="50%" cy="50%"
                 innerRadius="62%" outerRadius="88%" paddingAngle={2}
                 stroke="none">
              {data.map((_, i) => (
                <Cell key={i} fill={COLORS[i % COLORS.length]} />
              ))}
            </Pie>
            <Tooltip formatter={(v) => [`¥${Number(v).toLocaleString()}`, '']} />
            <Legend verticalAlign="bottom" height={24} formatter={(v) => <span className="text-xs">{v}</span>} />
          </PieChart>
        </ResponsiveContainer>
        {/* C4/F2：中心总费用（单扇区/多扇区均展示；CY-B2 优先分项 totalCost） */}
        <div className="pointer-events-none absolute inset-0 flex flex-col items-center justify-center">
          <p className="text-lg font-semibold">¥{formatTokenCount(centerTotal)}</p>
          <p className="text-xs text-ink-faint">估算费用</p>
        </div>
      </div>
      {mismatch && (
        <p className="text-center text-[10px] text-ink-faint">
          分项合计 ¥{breakdownSum.toLocaleString()} · 总估算 ¥{(totalFromBreakdown as number).toLocaleString()}
          （相差 ¥{Math.abs(breakdownSum - (totalFromBreakdown as number)).toLocaleString()}）
        </p>
      )}
      {!mismatch && hasTickets && (
        <p className="text-center text-[10px] text-ink-faint">
          总估算 ¥{estimatedCost.toLocaleString()} · 门票基于行程景点报价，其余为估算
        </p>
      )}
    </div>
  );
}
