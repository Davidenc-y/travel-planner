'use client';

import { attractionApi } from '@/lib/api/attraction';
import type { AttractionSuggest } from '@/types';
import { AttractionSuggestInput } from '@/components/feature/attraction-suggest-input';

/**
 * BX-3c1：单景点行编辑（A-6b）。
 *
 * <p>时间禁选：parseWindow(openHoursNorm ?? openHours) → [min,max]（null=全天，
 * 全时段 06:00-23:00 可选；30min 步进；区间外 option disabled）。row.unresolved
 * → 行首黄标「库内未匹配，保存前须重选」（与后端 40909 拦截语义一致）。地点列
 * 内嵌 AttractionSuggestInput（onPick 回填 openHoursNorm/openHours/cost 默认）。
 * 行新增[空行]由父层（editable-itinerary-section）持有 days 数组。</p>
 */
export type EditRow = {
  name: string;
  timeSlot?: string | null;
  cost?: number | null;
  notes?: string | null;
  openHoursNorm?: string | null;
  openHours?: string | null;
  unresolved?: boolean;
};

/** openHours 两列择一解析（R7-2 同规）：全天/空/不可解析/end<=start → null=无约束。 */
export function parseWindow(norm?: string | null, raw?: string | null): [number, number] | null {
  const text = (norm != null && norm.trim() !== '' ? norm : raw ?? '').trim();
  const m = text.match(/^(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})$/);
  if (!m) return null;
  const start = Number(m[1]) * 60 + Number(m[2]);
  const end = Number(m[3]) * 60 + Number(m[4]);
  return end <= start ? null : [start, end];
}

const DAY_START = 6 * 60;
const DAY_END = 23 * 60 + 30;

function toHHmm(min: number): string {
  return `${String(Math.floor(min / 60)).padStart(2, '0')}:${String(min % 60).padStart(2, '0')}`;
}

function slotBounds(timeSlot?: string | null): [string, string] | null {
  const m = (timeSlot ?? '').trim().match(/^(\d{2}:\d{2})-(\d{2}:\d{2})$/);
  return m ? [m[1], m[2]] : null;
}

/** BY-3b⑤（B5）：进编辑态 timeSlot 规范化补零（9:00-11:00 → 09:00-11:00），
 * 使下拉选择器可回显；非标准形态保留原值（后端格式硬校验兜底）。 */
export function normalizeTimeSlot(v?: string | null): string | null {
  const t = (v ?? '').trim();
  const m = t.match(/^(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})$/);
  if (!m) return t === '' ? null : v ?? null;
  const pad = (h: string, mm: string) => `${h.padStart(2, '0')}:${mm}`;
  return `${pad(m[1], m[2])}-${pad(m[3], m[4])}`;
}

export function EditAttractionRow(props: {
  row: EditRow;
  city: string;
  onChange: (next: EditRow) => void;
  onDelete: () => void;
}) {
  const { row, city, onChange, onDelete } = props;
  const window = parseWindow(row.openHoursNorm, row.openHours);
  const bounds = slotBounds(row.timeSlot);
  const options: string[] = [];
  for (let t = DAY_START; t <= DAY_END; t += 30) options.push(toHHmm(t));
  const disabled = (t: string, isEnd: boolean) => {
    if (!window) return false;
    const v = Number(t.slice(0, 2)) * 60 + Number(t.slice(3));
    return isEnd ? v > window[1] : v < window[0];
  };
  const setSlot = (which: 0 | 1, value: string) => {
    let start = which === 0 ? value : bounds?.[0] ?? '09:00';
    let end = which === 1 ? value : bounds?.[1] ?? '18:00';
    if (start > end) [start, end] = [end, start]; // BY-3b⑤（B5）：start>end 自动交换
    onChange({ ...row, timeSlot: `${start}-${end}` });
  };

  return (
    <div className="flex flex-wrap items-center gap-2 py-1" data-testid="edit-attraction-row">
      {row.unresolved && (
        <span
          className="rounded bg-amber-100 px-1 text-xs text-amber-700"
          data-testid="row-unresolved-marker"
          title="后端保存时将按 40909 拦截"
        >
          库内未匹配，保存前须重选
        </span>
      )}
      <div className="min-w-[10rem] flex-1">
        <AttractionSuggestInput
          value={row.name}
          city={city}
          onPick={(s: AttractionSuggest) =>
            onChange({
              ...row,
              name: s.name,
              openHoursNorm: s.openHoursNorm ?? null,
              openHours: s.openHours ?? null,
              unresolved: false,
              cost: row.cost ?? s.ticketPrice ?? null,
            })
          }
          onChange={(raw) =>
            // BY-3b⑧（R6-1/B3）：行内手输默认 unresolved=true（失去精确命中=与后端 40909 一致）；
            // 未改名的其它触发保留现态；清除仅 onPick/水合命中两通道
            onChange({
              ...row,
              name: raw,
              unresolved: raw.trim() === (row.name ?? '').trim() ? row.unresolved ?? true : true,
            })}
        />
      </div>
      <select
        data-testid="slot-start"
        className="border rounded px-1 py-1 text-sm"
        value={bounds?.[0] ?? ''}
        onChange={(e) => setSlot(0, e.target.value)}
      >
        <option value="">--:--</option>
        {options.map((t) => (
          <option key={`s-${t}`} value={t} disabled={disabled(t, false)}>
            {t}
          </option>
        ))}
      </select>
      <span className="text-xs text-gray-500">至</span>
      <select
        data-testid="slot-end"
        className="border rounded px-1 py-1 text-sm"
        value={bounds?.[1] ?? ''}
        onChange={(e) => setSlot(1, e.target.value)}
      >
        <option value="">--:--</option>
        {options.map((t) => (
          <option key={`e-${t}`} value={t} disabled={disabled(t, true)}>
            {t}
          </option>
        ))}
      </select>
      <input
        data-testid="row-cost"
        type="number"
        className="w-20 shrink-0 border rounded px-1 py-1 text-sm"
        placeholder="费用"
        value={row.cost ?? ''}
        onChange={(e) => onChange({ ...row, cost: e.target.value === '' ? null : Number(e.target.value) })}
      />
      <input
        data-testid="row-notes"
        className="min-w-[8rem] flex-1 border rounded px-1 py-1 text-sm"
        placeholder="备注"
        value={row.notes ?? ''}
        onChange={(e) => onChange({ ...row, notes: e.target.value })}
      />
      <button
        type="button"
        className="text-xs text-red-500 hover:underline"
        data-testid="row-delete"
        onClick={onDelete}
      >
        删除
      </button>
    </div>
  );
}

/**
 * R5-1 存量行水合：去重名串行 suggest（50ms 间隔，限频友好）取精确名等值命中→
 * 回填 openHours 双列 + 库内票价（仅 cost 为空时，不覆盖用户值）；未命中/查询失败
 * → unresolved=true（全天可选+行首标记，与后端 40909 一致）。同名多行共享结果。
 * BY-3b③（B2）：apply 改按 name 匹配（水合串行期间用户增删行/改名不再错位落行）；
 * 会话时效由调用方快照 token 把关（过期会话不落 state）。
 */
export async function hydrateAttractionRows(
  rows: EditRow[],
  destination: string,
  apply: (name: string, patch: Partial<EditRow>) => void,
): Promise<void> {
  const names: string[] = [];
  for (const row of rows) {
    const name = row.name?.trim();
    if (name && !names.includes(name)) names.push(name);
  }
  const hitByName = new Map<string, { hit: AttractionSuggest; fallbackCost: boolean }>();
  const missByName = new Set<string>();
  for (let i = 0; i < names.length; i++) {
    if (i > 0) await new Promise((r) => setTimeout(r, 50));
    const name = names[i];
    try {
      const res = await attractionApi.suggest({ city: destination, q: name, limit: 3 });
      const hit = (res.data.data ?? []).find((s: AttractionSuggest) => s.name === name);
      if (hit) {
        // 共享 patch 按 name 落行：仅当该名下所有行 cost 均为空才带票价兜底（不覆盖用户值）
        const sameName = rows.filter((r) => r.name?.trim() === name);
        const allEmpty = sameName.length > 0 && sameName.every((r) => r.cost == null);
        hitByName.set(name, { hit, fallbackCost: allEmpty });
      } else missByName.add(name);
    } catch {
      missByName.add(name);
    }
  }
  hitByName.forEach(({ hit, fallbackCost }, name) => {
    apply(name, {
      openHoursNorm: hit.openHoursNorm ?? null,
      openHours: hit.openHours ?? null,
      unresolved: false,
      ...(fallbackCost ? { cost: hit.ticketPrice ?? null } : {}),
    });
  });
  missByName.forEach((name) => {
    apply(name, { unresolved: true });
  });
}
