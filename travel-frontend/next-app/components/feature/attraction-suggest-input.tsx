'use client';

import { useEffect, useRef, useState } from 'react';
import { attractionApi } from '@/lib/api/attraction';
import type { AttractionSuggest } from '@/types';

/**
 * BX-3b：地点联想输入（手动编辑行内地点选择）。
 *
 * <p>受控 input + 300ms 防抖 suggest（seq 竞态丢弃过期响应）+ 下拉（name/type/
 * 评分/票价）。选中命中：onPick(AttractionSuggest)——父层据此回填 openHours/cost
 * 默认=ticketPrice；未选择手输：blur 保留原文本（父层按未解析处理，保存时后端
 * 40909 拦截），输入框文本零丢弃。</p>
 */
export function AttractionSuggestInput(props: {
  value: string;
  city: string;
  onPick: (s: AttractionSuggest) => void;
  onChange: (raw: string) => void;
}) {
  const [suggestions, setSuggestions] = useState<AttractionSuggest[]>([]);
  const [loading, setLoading] = useState(false);
  const [open, setOpen] = useState(false);
  const seqRef = useRef(0);
  const suppressRef = useRef(false); // BY-3b④（B4）：pick 后抑制下一次 effect（防回查已选项+下拉复开）

  useEffect(() => {
    if (suppressRef.current) {
      suppressRef.current = false;
      return;
    }
    const q = props.value.trim();
    if (!q || !props.city) {
      setSuggestions([]);
      setOpen(false);
      return;
    }
    const seq = ++seqRef.current;
    setLoading(true);
    const timer = setTimeout(async () => {
      try {
        const res = await attractionApi.suggest({ city: props.city, q, limit: 8 });
        if (seqRef.current !== seq) return; // 过期响应丢弃
        setSuggestions(res.data.data ?? []);
        setOpen(true);
      } catch {
        if (seqRef.current === seq) setSuggestions([]);
      } finally {
        if (seqRef.current === seq) setLoading(false);
      }
    }, 300);
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.value, props.city]);

  const pick = (s: AttractionSuggest) => {
    setOpen(false);
    suppressRef.current = true; // BY-3b④（B4）：本轮 onChange 引发的 effect 跳过联想回查
    props.onChange(s.name);
    props.onPick(s);
  };

  return (
    <div className="relative" data-testid="attraction-suggest-input">
      <input
        className="w-full border rounded px-2 py-1 text-sm"
        value={props.value}
        placeholder="输入地点名（可联想）"
        onChange={(e) => {
          props.onChange(e.target.value);
          setOpen(true);
        }}
        onBlur={() => {
          // 未选择手输：文本保留（不回填联想项），下拉仅收起
          setTimeout(() => setOpen(false), 150);
        }}
      />
      {loading && (
        <span className="absolute right-2 top-1 text-xs text-gray-400" data-testid="suggest-loading">
          联想中…
        </span>
      )}
      {open && suggestions.length > 0 && (
        <ul
          // BY-3c③：absolute→行内展开（低风险形态）——弹窗 overflow 裁切/窄屏边界溢出
          // 两缺陷面一次消除（随文档流推下，无遮盖无裁切；position-fixed+翻转需测量面，
          // A-6b 语义适配选静态流形态）
          className="mt-1 w-full bg-white border rounded shadow max-h-56 overflow-y-auto"
          data-testid="suggest-dropdown"
        >
          {suggestions.map((s) => (
            <li key={s.id}>
              <button
                type="button"
                className="w-full text-left px-2 py-1 text-sm hover:bg-gray-100"
                data-testid="suggest-option"
                onMouseDown={(e) => {
                  e.preventDefault(); // 先于 blur 命中选择
                  pick(s);
                }}
              >
                <span className="font-medium">{s.name}</span>
                {s.type && <span className="ml-1 text-xs text-gray-500">{s.type}</span>}
                {s.rating != null && <span className="ml-1 text-xs text-amber-600">★{s.rating}</span>}
                {s.ticketPrice != null && s.ticketPrice > 0 && (
                  <span className="ml-1 text-xs text-gray-500">¥{s.ticketPrice}</span>
                )}
                {s.ticketPrice === 0 && <span className="ml-1 text-xs text-green-600">免费</span>}
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
