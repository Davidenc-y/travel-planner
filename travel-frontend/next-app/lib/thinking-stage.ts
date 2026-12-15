/**
 * CR-A3：thinking stage 分组时间线纯函数——stage→图标/标签映射（集合=发射面实证：
 * 编排层 knowledge/intent/context/preference/resume/budget/routing + 复用提示亦用
 * routing + A1 supervisor + A2 writeback；未列 stage 走通用兜底渲染）
 * + 连续同 stage 合并分组。
 * RevealQueue 逐行揭示节奏不变（分组仅作用于已揭示集合，纯展示层）。
 */
import type { ThinkingLine } from '@/types';

export interface StageMeta { icon: string; label: string }

const STAGES: Record<string, StageMeta> = {
  knowledge:  { icon: '📚', label: '知识检索' },
  intent:     { icon: '🎯', label: '意图理解' },
  context:    { icon: '📂', label: '准备上下文' },
  preference: { icon: '🧭', label: '偏好分析' },
  resume:     { icon: '⏯', label: '断点恢复' },
  budget:     { icon: '🧩', label: '上下文组装' },
  supervisor: { icon: '🤖', label: '规划执行' },
  routing:    { icon: '✍️', label: '生成回答' },
  writeback:  { icon: '💾', label: '行程保存' },
};

export function stageMeta(stage?: string): StageMeta {
  return (stage && STAGES[stage]) || { icon: '•', label: stage || '处理中' };
}

/** 容错归一：旧本地态字符串条目（无 stage/ts）→ {stage:'',message,ts:0} */
export function normalizeThinkingLine(line: ThinkingLine | string): ThinkingLine {
  if (typeof line === 'string') {
    return { stage: '', message: line, ts: 0 };
  }
  return { stage: line.stage || '', message: line.message || '', ts: line.ts || 0 };
}

export interface ThinkingGroup {
  stage: string;
  meta: StageMeta;
  items: Array<{ message: string; ts: number; elapsedMs: number }>;
}

/** 连续同 stage 合并为一组；条目耗时=与上一条（全时间线序）ts 差值，首条=0；纯函数 */
export function groupThinkingLines(lines: Array<ThinkingLine | string>): ThinkingGroup[] {
  const groups: ThinkingGroup[] = [];
  let prevTs = 0;
  let first = true;
  for (const raw of lines) {
    const line = normalizeThinkingLine(raw);
    const elapsedMs = first ? 0 : Math.max(0, line.ts - prevTs);
    first = false;
    if (line.ts > 0) {
      prevTs = line.ts; // 旧本地态 ts=0 不回拖基准
    }
    const last = groups.length > 0 ? groups[groups.length - 1] : null;
    if (last && last.stage === line.stage) {
      last.items.push({ message: line.message, ts: line.ts, elapsedMs });
    } else {
      groups.push({
        stage: line.stage,
        meta: stageMeta(line.stage),
        items: [{ message: line.message, ts: line.ts, elapsedMs }],
      });
    }
  }
  return groups;
}
