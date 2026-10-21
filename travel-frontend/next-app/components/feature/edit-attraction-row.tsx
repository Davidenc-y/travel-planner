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
    const start = which === 0 ? value : bounds?.[0] ?? '09:00';
    const end = which === 1 ? value : bounds?.[1] ?? '18:00';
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
          onChange={(raw) => onChange({ ...row, name: raw, unresolved: row.unresolved && raw === row.name })}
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
        className="w-20 border rounded px-1 py-1 text-sm"
        placeholder="费用"
        value={row.cost ?? ''}
        onChange={(e) => onChange({ ...row, cost: e.target.value === '' ? null : Number(e.target.value) })}
      />
      <input
        data-testid="row-notes"
        className="w-28 border rounded px-1 py-1 text-sm"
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
 */
export async function hydrateAttractionRows(
  rows: EditRow[],
  destination: string,
  apply: (index: number, patch: Partial<EditRow>) => void,
): Promise<void> {
  const names: string[] = [];
  for (const row of rows) {
    const name = row.name?.trim();
    if (name && !names.includes(name)) names.push(name);
  }
  const hitByName = new Map<string, AttractionSuggest>();
  const missByName = new Set<string>();
  for (let i = 0; i < names.length; i++) {
    if (i > 0) await new Promise((r) => setTimeout(r, 50));
    const name = names[i];
    try {
      const res = await attractionApi.suggest({ city: destination, q: name, limit: 3 });
      const hit = (res.data.data ?? []).find((s: AttractionSuggest) => s.name === name);
      if (hit) hitByName.set(name, hit);
      else missByName.add(name);
    } catch {
      missByName.add(name);
    }
  }
  rows.forEach((row, index) => {
    const name = row.name?.trim();
    if (!name) return;
    const hit = hitByName.get(name);
    if (hit) {
      apply(index, {
        openHoursNorm: hit.openHoursNorm ?? null,
        openHours: hit.openHours ?? null,
        unresolved: false,
        ...(row.cost == null ? { cost: hit.ticketPrice ?? null } : {}),
      });
    } else if (missByName.has(name)) {
      apply(index, { unresolved: true });
    }
  });
}
