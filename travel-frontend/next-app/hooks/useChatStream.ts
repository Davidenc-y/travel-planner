'use client';

import { useCallback, useEffect, useRef, useSyncExternalStore } from 'react';
import { chatApi, getErrorMessage, httpErrorCode, isAbortError } from '@/lib/api';
import { ERROR_CODE } from '@/lib/constants';
import type { ThinkingLine } from '@/types';
import { prefersReducedMotion } from '@/lib/prefers-reduced-motion';

// M6-5：逐字揭示节奏——后端可能一次性爆发式发送全部分块，
// 前端按固定节奏消费待展示队列，保证“逐字直到完全展示”。
const REVEAL_INTERVAL_MS = 24;
const REVEAL_CHARS_PER_TICK = 3;
const REVEAL_WAIT_TIMEOUT_MS = 120_000;

// M6-48：单会话流式 UI 状态（切换会话不中断后端思考，各会话独立维护）
export interface StreamState {
  phase: 'idle' | 'thinking' | 'streaming';
  /** CR-A3：thinking 行（stage 分组时间线；ts=到达时刻供耗时计算） */
  thinkingLines: ThinkingLine[];
  streamingText: string;
}

// CY-E4 op a1：AnchorSuggestion 类型已删（后端 suggestion 载荷退役，渲染分支同批删）

export interface StreamedResult {
  text: string;
  sessionTitle?: string;
  /** B3/09 C-07：done 事件携带的本轮 token 数（后端已有字段，此前被丢弃） */
  tokens?: number;
  /** CS-C3：done 帧兜底归因（仅 fallback 轮发射；气泡尾部 subdued 行渲染） */
  fallbackReason?: string;
  /** M10-1b：业务错误已在 hook 内处理（如 40303 已提示+气泡），调用方不再兜底 */
  handled?: boolean;
  /** M25（E4 收尾）/M28-4：偏好-行程目的地冲突（source=anchor|itinerary，供提示卡） */
  preferenceConflict?: { preferredDestination: string; anchoredDestination: string; source?: string };
  /** M26-F3：本轮有效约束回写（供偏好标签动态同步） */
  preferenceSync?: {
    destination?: string;
    days?: number;
    budget?: string;
    party?: string;
    interests?: string[];
    startDate?: string;
  };
  /** CW-F6（#141）：done 帧顶层无锚定清标签信号 */
  anchorCleared?: boolean;
}

/** M10-1b：业务错误展示回调（page 只注入能力，不承载提示/气泡拼装逻辑） */
export interface ChatStreamErrorHandlers {
  onToastError?: (message: string) => void;
  onAssistantError?: (sid: string, content: string) => void;
}

/** M28-10：离场完成结果——页面切走期间完成的轮次暂存，回场后补收尾 */
export type AwayStreamResult = StreamedResult & { sid: string };

const EMPTY_STATES: Record<string, StreamState> = {};

function idleState(): StreamState {
  return { phase: 'idle', thinkingLines: [], streamingText: '' };
}

// ===== M28-10：模块级流状态存储——SSE 生命周期与状态脱离页面组件 =====
//
// chat → itinerary 等路由切换会卸载聊天页组件；此前流状态挂在组件内
// （useState/useRef），卸载 effect 主动 abort 在途 SSE，思考被硬中断。
// 提升为模块级单例后：路由切换仅取消订阅（流继续，回场即见），仅
// 浏览器刷新/关闭（连接随页面销毁，后端 cancellation 兜底）与用户
// 主动点停止会真正中断。
const store = {
  states: EMPTY_STATES as Record<string, StreamState>,
  listeners: new Set<() => void>(),
  // M6-5：待展示文本队列与揭示定时器（模块级，页面不在场也持续消费）
  pending: '',
  revealTimer: null as ReturnType<typeof setInterval> | null,
  // B3/09 C-03：按会话采集 thinking 文案（供轮次完成后生成执行过程摘要）
  // audit4（CR 审计段 tsc 抓修）：随 CR-A3 迁移为 ThinkingLine[]（原 string[] 残留致 tsc 三错）
  thinking: {} as Record<string, ThinkingLine[]>,
  // M6：在途 SSE 的 abort 手柄（仅用户主动停止使用）
  abort: null as AbortController | null,
  /** 最新挂载实例注入的"当前会话"读取器（离场期间保留最后值，reveal 判定用） */
  sidsGetter: null as (() => string | null) | null,
  /** 活动实例标识（0=页面不在场）；发起轮次捕获的标识不再活动 → 完成时暂存离场结果 */
  instanceId: 0,
  awayResults: new Map<string, AwayStreamResult>(),
  // CN-A4a：在途轮次档案（sendStreamWithRetry 入口写入、各收尾出口统一清）——
  // 供 A4b 会话恢复面的 handleStop 回退判定（activeTurnRef 为空时取此值）
  activeTurn: null as { sid: string; key: string; text: string } | null,
};

let instanceSeq = 0;

function commitStates(next: Record<string, StreamState>) {
  store.states = next;
  store.listeners.forEach((l) => l());
}

function subscribeStore(listener: () => void): () => void {
  store.listeners.add(listener);
  return () => store.listeners.delete(listener);
}

function getStoreSnapshot(): Record<string, StreamState> {
  return store.states;
}

function getServerStoreSnapshot(): Record<string, StreamState> {
  return EMPTY_STATES;
}

function mSetStreamState(sid: string, updater: (prev: StreamState) => StreamState) {
  const prev = store.states[sid] ?? idleState();
  const next = updater(prev);
  if (next === prev) return;   // CX-D1：等值短路（同引用不触发 listeners）
  commitStates({ ...store.states, [sid]: next });
}

function mClearStreamState(sid: string) {
  const next = { ...store.states };
  delete next[sid];
  commitStates(next);
}

/** 当前可见会话（最新挂载实例优先；离场期间回退发起实例的最后值） */
function sidsNow(fallback: () => string | null): string | null {
  return store.sidsGetter ? store.sidsGetter() : fallback();
}

// M6-5：停止逐字揭示定时器
function stopRevealTimer() {
  if (store.revealTimer !== null) {
    clearInterval(store.revealTimer);
    store.revealTimer = null;
  }
}

// M6-5：立即把剩余待展示文本全部渲染（reduced-motion / 收尾兜底）
function flushPendingStream(fallback: () => string | null) {
  if (store.pending !== '') {
    const rest = store.pending;
    store.pending = '';
    const sid = sidsNow(fallback);
    if (sid) {
      mSetStreamState(sid, (s) => ({ ...s, streamingText: s.streamingText + rest }));
    }
  }
  stopRevealTimer();
}

// M6-5：启动逐字揭示；reduced-motion 用户直接整体展示
function startRevealTimer(fallback: () => string | null) {
  if (store.revealTimer !== null) return;
  if (prefersReducedMotion()) {
    flushPendingStream(fallback);
    return;
  }
  store.revealTimer = setInterval(() => {
    if (store.pending === '') {
      stopRevealTimer();
      return;
    }
    const chunk = store.pending.slice(0, REVEAL_CHARS_PER_TICK);
    store.pending = store.pending.slice(REVEAL_CHARS_PER_TICK);
    const sid = sidsNow(fallback);
    if (sid) {
      mSetStreamState(sid, (s) => ({ ...s, streamingText: s.streamingText + chunk }));
    }
  }, REVEAL_INTERVAL_MS);
}

// M6-5：等待待展示队列清空（done 后仍把剩余字符逐字展示完再收尾）
function waitForRevealComplete(fallback: () => string | null): Promise<void> {
  return new Promise((resolve) => {
    const started = Date.now();
    const timer = setInterval(() => {
      if (store.pending === '') {
        clearInterval(timer);
        stopRevealTimer();
        resolve();
      } else if (Date.now() - started > REVEAL_WAIT_TIMEOUT_MS) {
        clearInterval(timer);
        flushPendingStream(fallback);
        resolve();
      }
    }, 50);
  });
}

/** M28-10：测试复位（模块单例跨用例持续，beforeEach 显式清空） */
export function __resetChatStreamStoreForTests() {
  stopRevealTimer();
  commitStates(EMPTY_STATES);
  store.pending = '';
  store.thinking = {};
  store.abort = null;
  store.activeTurn = null;
  store.sidsGetter = null;
  store.instanceId = 0;
  store.awayResults.clear();
}

/** CN-A4a：读取在途轮次档案（无在途轮次=null；A4b 恢复面 handleStop 回退判定用） */
export function getActiveTurn(): { sid: string; key: string; text: string } | null {
  return store.activeTurn;
}

/**
 * M6-58/T10：SSE 流式消费 + streamStates 按会话隔离 + reveal 逐字队列。
 *
 * <p>M28-10：状态与流生命周期提升为模块级（见 store），本 hook 变为薄订阅层——
 * 路由切换卸载组件不再中断在途 SSE；页面不在场期间完成的轮次经 awayResults
 * 暂存，回场后由 takeAwayResult 补收尾。</p>
 *
 * @param getCurrentSid 返回当前可见会话 id（供后台会话直接累积、前台进 reveal 队列）
 */
export function useChatStream(
  getCurrentSid: () => string | null,
  errorHandlers?: ChatStreamErrorHandlers,
) {
  const streamStates = useSyncExternalStore(
    subscribeStore, getStoreSnapshot, getServerStoreSnapshot);

  // M28-10：getCurrentSid 经 ref 读取——调用方通常每渲染传新箭头函数，
  // 直接进 effect 依赖会频繁重跑（instanceId 持续递增，在场轮次被误判离场）
  const getSidsRef = useRef(getCurrentSid);
  getSidsRef.current = getCurrentSid;

  // M28-10：挂载即接管"当前会话"读取器并标记活动实例；卸载不 abort、
  // 不清理流（保留 sidsGetter 最后值供离场 reveal 判定）
  useEffect(() => {
    const id = ++instanceSeq;
    store.instanceId = id;
    store.sidsGetter = () => getSidsRef.current();
    return () => {
      if (store.instanceId === id) store.instanceId = 0;
    };
  }, []);

  /** M6：SSE 流式发送（40904 同键 3s 退避，最多 4 次；业务 error 事件同样重试） */
  const sendStreamWithRetry = useCallback(async (
    sid: string,
    text: string,
    key: string,
    model?: string,
    anchorIds?: number[],
    preferences?: Record<string, unknown>,
  ): Promise<StreamedResult> => {
    // CN-A4a：在途轮次档案入口写入（重试循环共用同一档案，各收尾出口统一清）
    store.activeTurn = { sid, key, text };
    const maxAttempts = 4;
    let acc = '';
    let lastId = '';
    // M28-10：发起实例标识——完成时若页面已换实例（路由切走又回来），
    // 原实例的 setState 全部失效，结果转入 awayResults 由新实例补收尾
    const myInstance = store.instanceId;
    const doneState: {
      sessionTitle?: string;
      tokens?: number;
      /** CS-C3：done 帧兜底归因透出 */
      fallbackReason?: string;
      /** CR-A3：done 帧可选终稿（图流 token 流=裸文本，标注后全文经此替换展示） */
      finalContent?: string;
      preferenceConflict?: { preferredDestination: string; anchoredDestination: string; source?: string };
      preferenceSync?: {
        destination?: string;
        days?: number;
        budget?: string;
        party?: string;
        interests?: string[];
        startDate?: string;
      };
      anchorCleared?: boolean;
    } = {};
    store.thinking[sid] = [];
    const stashIfPageGone = (result: StreamedResult) => {
      const pageAlive = store.instanceId !== 0 && store.instanceId === myInstance;
      if (!pageAlive) {
        store.awayResults.set(sid, { ...result, sid });
      }
    };
    for (let attempt = 0; attempt < maxAttempts; attempt += 1) {
      const controller = new AbortController();
      store.abort = controller;
      try {
        await chatApi.sendMessageStream(sid, text, key, controller.signal, {
          onThinking: (p) => {
            // CR-A3：压入 {stage,message,ts}（stage 缺省=''；ts=到达时刻供耗时差值）
            const line: ThinkingLine = { stage: p.stage || '', message: p.message || '', ts: Date.now() };
            if (line.message) {
              const prevLines = store.thinking[sid] ?? [];
              if (!prevLines.some((l) => l.message === line.message)) {
                store.thinking[sid] = [...prevLines, line];
              }
            }
            mSetStreamState(sid, (s) => ({
              ...s,
              phase: 'thinking',
              thinkingLines: line.message && !s.thinkingLines.some((l) => l.message === line.message)
                ? [...s.thinkingLines, line]
                : s.thinkingLines,
            }));
          },
          onToken: (p) => {
            if (!p.text) return;
            acc += p.text;
            if (sidsNow(getCurrentSid) === sid) {
              // 当前可见会话：进待展示队列逐字揭示
              store.pending += p.text;
              // CX-D1（审计补做）：逐 token 热路径——phase 已是 streaming 时返回同引用，
              // 让 mSetStreamState 的等值短路真正生效（原先无条件展开新对象，短路永不命中）
              mSetStreamState(sid, (s) => (s.phase === 'streaming' ? s : { ...s, phase: 'streaming' }));
              startRevealTimer(getCurrentSid);
            } else {
              // 后台会话：直接累积，切回时整体可见（不逐字揭示）
              mSetStreamState(sid, (s) => ({
                ...s,
                phase: 'streaming',
                streamingText: s.streamingText + p.text,
              }));
            }
          },
          onDone: (p) => {
            doneState.sessionTitle = p.sessionTitle;
            doneState.tokens = p.tokens;
            // CS-C3：done 帧兜底归因（仅 fallback 轮发射）
            if (p.fallbackReason) {
              doneState.fallbackReason = p.fallbackReason;
            }
            // CR-A3：finalContent 可选消费（存在=替换 streamed 文本；阻塞路径无此字段=字节等价）
            if (p.finalContent) {
              doneState.finalContent = p.finalContent;
            }
            doneState.preferenceConflict = p.preferenceConflict;
            doneState.preferenceSync = p.preferenceSync;
            if (p.anchorCleared) {
              doneState.anchorCleared = true;
            }
          },
          onId: (id) => {
            lastId = id;
          },
          onError: (p) => {
            const e: any = new Error(p.message || '流式处理失败');
            e.code = p.code;
            throw e;
          },
        }, lastId || undefined, model, anchorIds, preferences);
        // M6-5：流结束不代表展示结束——等逐字揭示完成后才返回最终文本
        await waitForRevealComplete(getCurrentSid);
        // CR-A3：done 帧 finalContent 消费——图流路径 token 流=LLM 裸文本
        // （grounding/链接标注只落库），finalContent 存在=替换 streamed 文本；
        // 字段缺失（阻塞路径/旧后端）=回退 streamed 文本（现行为字节等价）
        let finalText = acc;
        if (doneState.finalContent) {
          finalText = doneState.finalContent;
          mSetStreamState(sid, (s) => ({ ...s, streamingText: finalText }));
        }
        const result: StreamedResult = {
          text: finalText,
          sessionTitle: doneState.sessionTitle,
          tokens: doneState.tokens,
          fallbackReason: doneState.fallbackReason,
          preferenceConflict: doneState.preferenceConflict,
          preferenceSync: doneState.preferenceSync,
          anchorCleared: doneState.anchorCleared,
        };
        stashIfPageGone(result);
        store.activeTurn = null; // CN-A4a：成功收尾清档案
        return result;
      } catch (err: unknown) {
        if (isAbortError(err)) {
          store.activeTurn = null; // CN-A4a：用户中止收尾清档案
          throw err;
        }
        const code = httpErrorCode(err);
        if (code === 40904 && attempt < maxAttempts - 1) {
          await new Promise((r) => setTimeout(r, 3000));
          continue;
        }
        // M10-1b：40303 额度不足——本 hook 统一 toast + assistant 气泡后收尾，
        // page 不再重复拼装（不重试、不回退 JSON）
        if (code === ERROR_CODE.MODEL_QUOTA_EXCEEDED) {
          const quotaText = getErrorMessage(err);
          errorHandlers?.onToastError?.(quotaText);
          errorHandlers?.onAssistantError?.(sid, `⚠️ ${quotaText}`);
          const handled: StreamedResult = { text: '', handled: true };
          stashIfPageGone(handled);
          store.activeTurn = null; // CN-A4a：handled 收尾清档案
          return handled;
        }
        // CS-C3（修订⑦配套）：40309 用户配额/服务预算超限——镜像 40303 handled 形态
        // （toast 动态 message+⚠️ 气泡，handled=true 禁 JSON 重试）
        if (code === ERROR_CODE.USAGE_LIMIT) {
          const quotaText = getErrorMessage(err);
          errorHandlers?.onToastError?.(quotaText);
          errorHandlers?.onAssistantError?.(sid, `⚠️ ${quotaText}`);
          const handled: StreamedResult = { text: '', handled: true };
          stashIfPageGone(handled);
          store.activeTurn = null;
          return handled;
        }
        // CY 事故修复：40314 单次请求用量上限（后端已在调用前拦停）——同 40309 的 handled 形态；
        // handled=true 禁 JSON 重试：重试等于把同样的花费再来一遍
        if (code === ERROR_CODE.MODEL_TURN_LIMIT_EXCEEDED) {
          const limitText = getErrorMessage(err);
          errorHandlers?.onToastError?.(limitText);
          errorHandlers?.onAssistantError?.(sid, `⚠️ ${limitText}`);
          const handled: StreamedResult = { text: '', handled: true };
          stashIfPageGone(handled);
          store.activeTurn = null;
          return handled;
        }
        // P1：中途断线（网络错误、无业务码）且已收到部分内容 → 同键 + Last-Event-ID 续传
        if (!code && lastId && acc && attempt < maxAttempts - 1) {
          await new Promise((r) => setTimeout(r, 1000));
          continue;
        }
        store.activeTurn = null; // CN-A4a：不可恢复错误收尾清档案
        throw err;
      } finally {
        if (store.abort === controller) {
          store.abort = null;
        }
      }
    }
    store.activeTurn = null; // CN-A4a：重试耗尽清档案
    throw new Error('发送超时，请稍后重试');
  }, [getCurrentSid, errorHandlers]);

  /** M6：主动停止当前在途 SSE（handleStop 用；仅用户主动停止） */
  const abortStream = useCallback(() => {
    store.abort?.abort();
  }, []);

  /** M6-48：切换会话——停止当前会话逐字揭示并清空待展示队列（不中断后端流） */
  const stopRevealForSwitch = useCallback(() => {
    stopRevealTimer();
    store.pending = '';
  }, []);

  /** B3/09 C-03：读取指定会话本轮 thinking 文案（轮次完成后、clearStream 前调用） */
  const getThinkingLines = useCallback((sid: string): ThinkingLine[] => store.thinking[sid] ?? [], []);

  /** 轮次收尾清理：清流态 + 停揭示 + 清队列与 abort 引用 */
  const clearStream = useCallback((sid: string) => {
    mClearStreamState(sid);
    stopRevealTimer();
    store.pending = '';
    delete store.thinking[sid];
    store.abort = null;
  }, []);

  /** M28-10：消费离场完成结果（页面挂载/切会话时机调用，一次性） */
  const takeAwayResult = useCallback((sid: string): AwayStreamResult | undefined => {
    const r = store.awayResults.get(sid);
    if (r) store.awayResults.delete(sid);
    return r;
  }, []);

  return {
    streamStates,
    setStreamState: mSetStreamState,
    clearStreamState: mClearStreamState,
    sendStreamWithRetry,
    abortStream,
    stopRevealForSwitch,
    clearStream,
    getThinkingLines,
    takeAwayResult,
    getActiveTurn, // CN-A4a：在途轮次档案读取（恢复面回退判定）
  };
}
