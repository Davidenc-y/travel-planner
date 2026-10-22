'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import { itineraryApi } from '@/lib/api/itinerary';
import type { DayPlan, ItineraryContentEditPayload, ItineraryContentEditResult } from '@/types';
import {
  EditAttractionRow,
  hydrateAttractionRows,
  normalizeTimeSlot,
  type EditRow,
} from '@/components/feature/edit-attraction-row';

/**
 * BX-3c2：展示↔编辑切换的行程编辑区（A-6）。
 *
 * <p>展示态=现状渲染+旁侧「编辑」按钮；编辑态=天行卡片（date/summary/hotelSuggestion/
 * transportMode 可编辑+删天/增天[空天追加，date=前一天+1]+行新增/删除，内嵌 BX-3c1
 * 行组件）+预算面板五分类实时求和（useMemo）+保存/取消。进入编辑态触发存量行水合
 * （R5-1，hydrateAttractionRows）。保存=构建 ItineraryContentEditPayload 走
 * itineraryApi.editContent（40910 重试经 confirmedOverlap 由接入层翻转；取消=丢弃
 * draft 回展示态）。</p>
 */
type DraftRow = EditRow;
type DraftDay = {
  date: string;
  summary: string;
  transportMode: string;
  hotelSuggestion: string;
  rows: DraftRow[];
};

export type BudgetDraft = {
  ticketCost: number | null;
  mealCost: number | null;
  transportCost: number | null;
  hotelCost: number | null;
  otherCost: number | null;
  currency: string | null;
  notes: string | null;
};

function toDraftRow(v: { name: string; timeSlot?: string; cost?: number; notes?: string }): DraftRow {
  // BY-3b⑤（B5）：进编辑态 timeSlot 规范化补零（下拉选择器可回显）
  return { name: v.name, timeSlot: normalizeTimeSlot(v.timeSlot), cost: v.cost ?? null, notes: v.notes ?? null };
}

function nextDate(prev?: string): string {
  const m = (prev ?? '').match(/^(\d{4})-(\d{2})-(\d{2})/);
  if (!m) return '';
  // 纯 UTC 算术（local parse+toISOString 在 +08 会偏移一天）
  const d = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]) + 1));
  return d.toISOString().slice(0, 10);
}

export function EditableItinerarySection(props: {
  itineraryId: number;
  destination: string;
  dayPlans: DayPlan[];
  initialBudget?: Partial<BudgetDraft>;
  confirmedOverlap?: boolean;
  /** BX-3d：保存异常分型回调（接入层做 40909~40912 提示与 40910 确认流；未传=原样上抛） */
  onError?: (err: unknown) => void;
  onSaved: (r: ItineraryContentEditResult) => void;
}) {
  const [editing, setEditing] = useState(false);
  const [draftDays, setDraftDays] = useState<DraftDay[]>([]);
  const [budgetDraft, setBudgetDraft] = useState<BudgetDraft>({
    ticketCost: null, mealCost: null, transportCost: null, hotelCost: null,
    otherCost: null, currency: 'CNY', notes: null,
  });
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const editSessionRef = useRef(0); // BY-3b③（B2）：进编辑态快照 token（过期水合回包不落 state）
  const baselineRef = useRef<string>(''); // BY-3b⑥（B6）：编辑态脏判定基线

  const total = useMemo(
    () =>
      (budgetDraft.ticketCost ?? 0) + (budgetDraft.mealCost ?? 0) +
      (budgetDraft.transportCost ?? 0) + (budgetDraft.hotelCost ?? 0) +
      (budgetDraft.otherCost ?? 0),
    [budgetDraft],
  );

  // BY-3b⑥（B6）：编辑态 beforeunload 拦截（防误关丢失未保存草稿）
  useEffect(() => {
    if (!editing || typeof window === 'undefined') return undefined;
    const handler = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', handler);
    return () => window.removeEventListener('beforeunload', handler);
  }, [editing]);

  const startEditing = () => {
    const drafts: DraftDay[] = props.dayPlans.map((d) => ({
      date: d.date ?? '',
      summary: d.summary ?? '',
      transportMode: d.transportMode ?? '',
      hotelSuggestion: d.hotelSuggestion ?? '',
      rows: (d.attractions ?? []).map(toDraftRow),
    }));
    setDraftDays(drafts);
    const budget: BudgetDraft = {
      ticketCost: props.initialBudget?.ticketCost ?? null,
      mealCost: props.initialBudget?.mealCost ?? null,
      transportCost: props.initialBudget?.transportCost ?? null,
      hotelCost: props.initialBudget?.hotelCost ?? null,
      otherCost: props.initialBudget?.otherCost ?? null,
      currency: props.initialBudget?.currency ?? 'CNY',
      notes: props.initialBudget?.notes ?? null,
    };
    setBudgetDraft(budget);
    baselineRef.current = JSON.stringify({ drafts, budget });
    setEditing(true);
    setSaveError(null);
    // R5-1：进入编辑态的存量行水合（异步回填 openHours/票价/unresolved 标记）；
    // BY-3b③（B2）：按 name 匹配落行+快照 token（串行水合期间增删行/改名不错位，
    // 过期会话回包直接丢弃）
    const session = ++editSessionRef.current;
    const flat: DraftRow[] = drafts.flatMap((d) => d.rows);
    void hydrateAttractionRows(flat, props.destination, (name, patch) => {
      if (editSessionRef.current !== session) return;
      setDraftDays((prev) => prev.map((day) => ({
        ...day,
        rows: day.rows.map((row) =>
          ((row.name ?? '').trim() !== '' && (row.name ?? '').trim() === name
            ? { ...row, ...patch }
            : row)),
      })));
    });
  };

  const cancel = () => {
    // BY-3b⑥（B6）：有未保存改动时取消二次确认
    const dirty = JSON.stringify({
      drafts: draftDays,
      budget: budgetDraft,
    }) !== baselineRef.current;
    if (dirty && typeof window !== 'undefined' && !window.confirm('有未保存的修改，确定放弃并退出编辑？')) {
      return;
    }
    setEditing(false);
    setDraftDays([]);
    setSaveError(null);
  };

  const patchRow = (dayIdx: number, rowIdx: number, next: DraftRow) => {
    setDraftDays((prev) => prev.map((d, i) => (i !== dayIdx ? d : {
      ...d,
      rows: d.rows.map((r, j) => (j !== rowIdx ? r : next)),
    })));
  };

  const addRow = (dayIdx: number) => {
    setDraftDays((prev) => prev.map((d, i) => (i !== dayIdx ? d : {
      ...d,
      rows: [...d.rows, { name: '', timeSlot: null, cost: null, notes: null, unresolved: true }],
    })));
  };

  const removeRow = (dayIdx: number, rowIdx: number) => {
    setDraftDays((prev) => prev.map((d, i) => (i !== dayIdx ? d : {
      ...d,
      rows: d.rows.filter((_, j) => j !== rowIdx),
    })));
  };

  const addDay = () => {
    setDraftDays((prev) => [...prev, {
      date: nextDate(prev[prev.length - 1]?.date),
      summary: '',
      transportMode: '',
      hotelSuggestion: '',
      rows: [],
    }]);
  };

  const removeDay = (dayIdx: number) => {
    setDraftDays((prev) => prev.filter((_, i) => i !== dayIdx));
  };

  const save = async () => {
    setSaving(true);
    setSaveError(null);
    try {
      const payload: ItineraryContentEditPayload = {
        content: {
          routePlan: {
            days: draftDays.map((d, i) => ({
              day: i + 1,
              date: d.date || null,
              summary: d.summary || null,
              attractions: d.rows.map((r) => ({
                name: r.name,
                timeSlot: r.timeSlot ?? null,
                cost: r.cost ?? null,
                notes: r.notes ?? null,
              })),
              transportMode: d.transportMode || null,
              hotelSuggestion: d.hotelSuggestion || null,
            })),
          },
          budgetEstimate: budgetDraft,
        },
        confirmedOverlap: props.confirmedOverlap ?? false,
      };
      const res = await itineraryApi.editContent(props.itineraryId, payload);
      props.onSaved(res.data.data);
    } catch (err) {
      if (props.onError) {
        props.onError(err); // 接入层分型（40910 确认流/其余 toast）
      } else {
        throw err;
      }
    } finally {
      setSaving(false);
    }
  };

  if (!editing) {
    return (
      <div data-testid="itinerary-section-view">
        {/* BY-3c①：编辑按钮 absolute→行内流（窄屏与首行标题重叠缺陷面） */}
        <button
          type="button"
          className="mb-2 inline-block text-sm text-blue-600 hover:underline"
          data-testid="edit-enter"
          onClick={startEditing}
        >
          编辑
        </button>
        {props.dayPlans.map((d, i) => (
          <div key={i} className="mb-3" data-testid="view-day">
            <div className="text-sm font-medium">
              第{i + 1}天{d.date ? `（${d.date}）` : ''} {d.summary}
            </div>
            <ul className="ml-4 text-sm text-gray-700">
              {(d.attractions ?? []).map((a, j) => (
                <li key={j}>
                  {a.timeSlot ? `${a.timeSlot} ` : ''}
                  {a.name}
                  {a.cost != null ? `（¥${a.cost}）` : ''}
                </li>
              ))}
            </ul>
          </div>
        ))}
      </div>
    );
  }

  return (
    <div data-testid="itinerary-section-edit">
      {draftDays.map((d, i) => (
        <div key={i} className="mb-4 rounded border p-3" data-testid="edit-day">
          <div className="mb-2 flex flex-wrap items-center gap-2">
            <input
              data-testid="day-date"
              type="date"
              className="border rounded px-1 py-1 text-sm"
              value={d.date}
              onChange={(e) => setDraftDays((prev) => prev.map((x, j) =>
                (j === i ? { ...x, date: e.target.value } : x)))}
            />
            <input
              data-testid="day-summary"
              className="min-w-0 flex-1 border rounded px-1 py-1 text-sm"
              placeholder="当日主题"
              value={d.summary}
              onChange={(e) => setDraftDays((prev) => prev.map((x, j) =>
                (j === i ? { ...x, summary: e.target.value } : x)))}
            />
            <input
              data-testid="day-hotel"
              className="min-w-[9rem] flex-1 border rounded px-1 py-1 text-sm"
              placeholder="酒店建议"
              value={d.hotelSuggestion}
              onChange={(e) => setDraftDays((prev) => prev.map((x, j) =>
                (j === i ? { ...x, hotelSuggestion: e.target.value } : x)))}
            />
            <input
              data-testid="day-transport"
              className="min-w-[6rem] border rounded px-1 py-1 text-sm"
              placeholder="交通"
              value={d.transportMode}
              onChange={(e) => setDraftDays((prev) => prev.map((x, j) =>
                (j === i ? { ...x, transportMode: e.target.value } : x)))}
            />
            <button
              type="button"
              className="text-xs text-red-500 hover:underline"
              data-testid="day-delete"
              onClick={() => removeDay(i)}
            >
              删除天
            </button>
          </div>
          {d.rows.map((row, j) => (
            <EditAttractionRow
              key={j}
              row={row}
              city={props.destination}
              onChange={(next) => patchRow(i, j, next)}
              onDelete={() => removeRow(i, j)}
            />
          ))}
          <button
            type="button"
            className="mt-1 text-xs text-blue-600 hover:underline"
            data-testid="row-add"
            onClick={() => addRow(i)}
          >
            + 新增行程行
          </button>
        </div>
      ))}
      <button
        type="button"
        className="mb-3 text-xs text-blue-600 hover:underline"
        data-testid="day-add"
        onClick={addDay}
      >
        + 新增一天（空天）
      </button>

      <div className="mb-3 rounded border p-3" data-testid="budget-panel">
        <div className="mb-2 text-sm font-medium">预算（五分类，总额实时求和）</div>
        <div className="flex flex-wrap gap-2">
          {([
            ['ticketCost', '门票'], ['mealCost', '餐饮'], ['transportCost', '交通'],
            ['hotelCost', '住宿'], ['otherCost', '其他'],
          ] as const).map(([key, label]) => (
            <label key={key} className="text-xs">
              {label}
              <input
                data-testid={`budget-${key}`}
                type="number"
                className="ml-1 w-24 min-w-0 border rounded px-1 py-1 text-sm"
                value={budgetDraft[key] ?? ''}
                onChange={(e) => setBudgetDraft((prev) => ({
                  ...prev,
                  [key]: e.target.value === '' ? null : Number(e.target.value),
                }))}
              />
            </label>
          ))}
          <span className="text-sm font-semibold" data-testid="budget-total">
            总额 ¥{total}
          </span>
        </div>
      </div>

      {saveError && (
        <div className="mb-2 text-sm text-red-600" data-testid="save-error">{saveError}</div>
      )}
      <div className="flex gap-2">
        <button
          type="button"
          className="rounded bg-blue-600 px-3 py-1 text-sm text-white disabled:opacity-50"
          data-testid="save-btn"
          disabled={saving}
          onClick={save}
        >
          {saving ? '保存中…' : '保存'}
        </button>
        <button
          type="button"
          className="rounded border px-3 py-1 text-sm"
          data-testid="cancel-btn"
          onClick={cancel}
        >
          取消
        </button>
      </div>
    </div>
  );
}
