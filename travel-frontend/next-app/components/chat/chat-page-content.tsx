'use client';

/**
 * M28-17：聊天页全部内容（自 app/chat/page.tsx 原样迁出）。
 *
 * <p>迁移动机：IDEA/IDEA 系 IDE 对 Next.js "use client" 入口文件（page.tsx）启用
 * TS71007 检查——入口文件内组件的 props 必须可序列化，导致页面内部正常的
 * client-to-client 回调传参（onSend/onToggle/…）全部误报。组件迁至普通文件后，
 * page.tsx 仅保留无 props 薄壳，警告全部消除；行为零变化。</p>
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import { toast } from 'sonner';
import { ArrowDown } from 'lucide-react';
import { chatApi, getErrorMessage, httpErrorCode, isAbortError, itineraryApi, modelApi, reconcileStopLocalState, reportClientEvent } from '@/lib/api';
import { useAuth } from '@/lib/auth-context';
import type { ChatMessage, ChatResponse, ModelOption } from '@/types';
import { generateUUID } from '@/lib/utils';
import { guardInput } from '@/lib/input-guard';
import { ERROR_CODE, FALLBACK_REASON_TEXT, STREAM_FALLBACK_NOTICE_ENABLED } from '@/lib/constants';
import { QuotaBadge } from '@/components/chat/QuotaBadge';
import { Skeleton } from '@/components/ui/skeleton';
import { TurnScrollbar } from '@/components/chat/TurnScrollbar';
import { Button } from '@/components/ui/button';
import { MessageStreamWrapper, type InterruptedTurn } from '@/components/chat/panels/message-stream-wrapper';
import { useSessionAnchor } from '@/hooks/useSessionAnchor';
import { useSessionPreference } from '@/hooks/useSessionPreference';
import { mergePreferenceSync } from '@/lib/schemas';
import { invalidateSwr, useApiQuery } from '@/lib/use-api-query';
import { mergePreferenceFromItinerary } from '@/lib/preference-merge';
import { PreferencePanelWrapper } from '@/components/chat/panels/preference-panel-wrapper';
import { ChatHeader } from '@/components/chat/ChatHeader';
import { useChatStream } from '@/hooks/useChatStream';
import { useSessionList } from '@/hooks/useSessionList';
import { useModelPreference } from '@/hooks/useModelPreference';
import { ComposerAreaWrapper } from '@/components/chat/panels/composer-area-wrapper';
import { SessionListSidebar } from '@/components/chat/panels/session-list-sidebar';

/**
 * M6-58/T10 + B3（09）：聊天页布局编排。
 *
 * <p>会话列表/消息气泡纯展示组件在 components/chat（SessionList、MessageBubble）；
 * SSE 流式与 reveal 队列在 hooks/useChatStream；会话 CRUD/置顶/标题在
 * hooks/useSessionList。本文件仅保留跨域状态装配（消息、草稿、当前会话、
 * 中断轮次、发送编排）与 M5-1/M6-47/M6-48 竞态防护。</p>
 *
 * <p>09 增量：C-01 多行 Composer（Enter 发送/Shift+Enter 换行/Esc 清草稿/自动增高）、
 * C-02 流式 Markdown（守卫在 StreamingBubble）、C-03 执行过程块（thinkingRef 采集）、
 * C-04 重新生成/编辑重发（asNew 语义：新 key 新轮次，历史不删改）、C-05 侧栏搜索分组
 * 与会话头部/窄屏抽屉、C-06 空态推荐词、C-07 tokens/耗时、C-11 键盘、C-12 日期分隔。
 * 停止按钮仍仅 thinking 阶段（M6-49 现状，C-08/D-18 待后端确认）。</p>
 */
// ===== CN-A4b：会话恢复（sessionStorage 'travel.chat.activeSession'={sid,uid}）=====
// 写点=handleSelectSession/onEnterSelect/createSession 成功；清点=handleNewSession/
// handleCloseSession 当前会话；恢复=初始化器直读（uid 已知且匹配）+loadSessions 后
// 校验（sid∈sessions 否则清键）。uid 不符不恢复（会话 id 不入分享链接/history——裁决记录）。
import { ACTIVE_SESSION_KEY, LAST_SENT_ANCHOR_KEY, LAST_SENT_MODEL_KEY } from '@/lib/storage-keys';
import { POLL_MS } from '@/lib/constants';
import { prefersReducedMotion } from '@/lib/prefers-reduced-motion';

function readActiveSession(): { sid: string; uid: string | number | null } | null {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.sessionStorage.getItem(ACTIVE_SESSION_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as { sid?: unknown; uid?: unknown };
    if (typeof parsed.sid !== 'string' || !parsed.sid) return null;
    return {
      sid: parsed.sid,
      uid: typeof parsed.uid === 'string' || typeof parsed.uid === 'number' ? parsed.uid : null,
    };
  } catch {
    return null;
  }
}

function writeActiveSession(sid: string, uid: string | number | null): void {
  if (typeof window === 'undefined') return;
  try {
    window.sessionStorage.setItem(ACTIVE_SESSION_KEY, JSON.stringify({ sid, uid }));
  } catch {
    /* 配额/隐私模式：恢复面为增强功能，静默 */
  }
}

function clearActiveSession(): void {
  if (typeof window === 'undefined') return;
  try {
    window.sessionStorage.removeItem(ACTIVE_SESSION_KEY);
  } catch {
    /* 同上 */
  }
}

function ChatContent() {
  const router = useRouter();
  const { userId, isAuthenticated, authLoading } = useAuth();
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  // CN-A4b：初始化器仅 uid 已知且匹配时直读恢复；uid 未知（authLoading）场景由
  // loadSessions 后的校验 effect 兜底恢复/清键
  const [currentSessionId, setCurrentSessionId] = useState<string | null>(() => {
    const saved = readActiveSession();
    return saved && saved.uid != null && saved.uid === userId ? saved.sid : null;
  });
  // M5-1：草稿按会话隔离（未选中会话时使用 '__new__'）
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const [sending, setSending] = useState(false);
  const [creatingSession, setCreatingSession] = useState(false);
  // M5-1：滚动状态（回到底部按钮）
  const [isNearBottom, setIsNearBottom] = useState(true);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const messagesEndRef = useRef<HTMLDivElement>(null);
  const scrollRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const instantScrollRef = useRef(true);
  const nearBottomRef = useRef(true);
  const creatingRef = useRef(false);
  const sendingRef = useRef(false);
  // M5-1：历史请求竞态防护——切会话/新建会话后，过期历史响应不得覆盖当前消息
  const historySidRef = useRef<string | null>(null);
  const currentSessionRef = useRef<string | null>(null);
  // M6-59：新建会话乐观消息保护——getHistory 空响应不得覆盖已显示的用户消息
  const freshSessionRef = useRef<string | null>(null);
  // M6-48：后台会话完成回复 → 会话列表右侧红点提示（点进会话后清除）
  const [completedTurns, setCompletedTurns] = useState<Record<string, boolean>>({});
  // M6-36：每会话最多一个中断轮次（重试/新消息时清除）
  const [interruptedTurns, setInterruptedTurns] = useState<Record<string, InterruptedTurn>>({});
  const interruptedRef = useRef<Record<string, InterruptedTurn>>({});
  // CW-F7（#140）：刷新竞态兜底轮询的控制器（切会话/卸载即停）
  const interruptPollControllerRef = useRef<AbortController | null>(null);
  // CW 审计修复（CW-F7）：组件卸载时立即中止在途短轮询，防止残留 6s 空跑
  useEffect(() => () => {
    interruptPollControllerRef.current?.abort();
  }, []);
  const activeTurnRef = useRef<{ sid: string; key: string; text: string } | null>(null);
  const stopRequestedRef = useRef(false);
  // M28-10：phase 转变监听（离场轮次结束补拉）与"本实例轮次刚结束"标记
  const prevPhaseRef = useRef<string | undefined>(undefined);
  const ownTurnDoneRef = useRef(false);
  // B3/09 C-03/C-07：本轮执行耗时起点（success 时与 thinkingRef 一起生成 process）
  const turnStartRef = useRef<number>(0);
  // B3/09 C-04：消息镜像（regenerate 取最后一条 user 文本用，避免闭包过期）
  const messagesRef = useRef<ChatMessage[]>([]);
  useEffect(() => {
    messagesRef.current = messages;
  }, [messages]);

  const setInterruptedMap = (
    updater: (prev: Record<string, InterruptedTurn>) => Record<string, InterruptedTurn>,
  ) => {
    setInterruptedTurns((prev) => {
      const next = updater(prev);
      interruptedRef.current = next;
      return next;
    });
  };

  // M6-49：回复完成（成功/兜底）→ 当前会话直接追加，否则红点提示；并置顶会话
  const appendAssistantOrNotify = (sid: string, msg: ChatMessage) => {
    if (currentSessionRef.current === sid) {
      setMessages((prev) => [...prev, msg]);
    } else {
      setCompletedTurns((prev) => ({ ...prev, [sid]: true }));
    }
    sessionList.finalizeTurnSession(sid);
  };

  const sessionList = useSessionList(userId ?? null);
  const chatStream = useChatStream(() => currentSessionRef.current, {
    // M10-1b：40303 提示/气泡逻辑下沉 hook（page 只注入展示能力）
    onToastError: (msg) => toast.error(msg),
    onAssistantError: (sid, content) => {
      const quotaMsg: ChatMessage = {
        sessionId: sid,
        role: 'assistant',
        content,
        localKey: `a-${crypto.randomUUID()}`,
      };
      appendAssistantOrNotify(sid, quotaMsg);
    },
  });
  // M7 Batch 3：用户模型偏好（'' = 智能默认）
  const modelPref = useModelPreference();
  // CT-B1（R1-a）：模型切换发送时提示——判据=该会话上次成功发送携带的模型（per-session
  // localStorage 持久化=刷新判据连续；SSR 安全 mount 后水合，模式照抄 useModelPreference）。
  // 显示名与 ModelSelector 同源（cacheKey 'chat:models' 合流=零额外请求）。
  const { data: chatModels } = useApiQuery<ModelOption[]>(
    useCallback(() => modelApi.list().then((res) => res.data.data || []), []),
    [],
    { cacheKey: 'chat:models', staleMs: POLL_MS.modelList });
  const [modelSwitchNotice, setModelSwitchNotice] = useState<{ from: string; to: string; sid: string } | null>(null);
  const modelSwitchTimerRef = useRef<number | undefined>(undefined);
  const lastSentModelRef = useRef<Record<string, string>>({});
  useEffect(() => {
    try {
      const saved = localStorage.getItem(LAST_SENT_MODEL_KEY);
      if (saved) lastSentModelRef.current = JSON.parse(saved) as Record<string, string>;
    } catch {
      // localStorage 不可用=判据空（本轮不弹横幅，零行为差异）
    }
    return () => {
      if (modelSwitchTimerRef.current !== undefined) window.clearTimeout(modelSwitchTimerRef.current);
    };
  }, []);
  const writeLastSentModel = useCallback((sid: string, model: string) => {
    lastSentModelRef.current = { ...lastSentModelRef.current, [sid]: model };
    try {
      localStorage.setItem(LAST_SENT_MODEL_KEY, JSON.stringify(lastSentModelRef.current));
    } catch {
      // 持久化失败=仅内存判据（本轮内仍连续）
    }
  }, []);
  // CT-B2（R1-b）：发送时锚定差分——本次实际携带的 effectiveAnchorIds vs 上次成功发送
  // 集不同 → SYSTEM 提示（文案=原 anchor-panel-wrapper 即时条同源；本地前插至本轮 user
  // 消息前+appendSystemNote 端点复用落库）。首次成功发送=静默登记（同旧"加载完成首帧
  // 静默锚定"语义）；自动锚定变化同样延迟至下次发送呈现（提示与生效同步）。
  const emitAnchorChangeNoteIfDiffed = (sid: string) => {
    const prevIds = lastSentAnchorRef.current[sid];
    const curr = effectiveAnchorIds;
    if (prevIds === undefined) {
      writeLastSentAnchor(sid, curr);
      return;
    }
    const added = curr.filter((x) => !prevIds.includes(x));
    const removed = prevIds.filter((x) => !curr.includes(x));
    if (added.length === 0 && removed.length === 0) return;
    const titleOf = (id: number) =>
      (effectiveAnchorBriefs as Record<number, { id: number; title?: string }>)?.[id]?.title
      ?? (anchorState.briefs as Record<number, { title?: string }>)?.[id]?.title
      ?? `行程 #${id}`;
    let text: string;
    let noteType: string;
    let noteParams: Record<string, string>;
    if (added.length === 1 && removed.length === 1) {
      noteType = 'anchor-switch';
      noteParams = { removedTitle: titleOf(removed[0]), addedTitle: titleOf(added[0]) };
      text = `已从行程「${noteParams.removedTitle}」切换到行程「${noteParams.addedTitle}」`;
    } else if (added.length === 1) {
      noteType = 'anchor-set';
      noteParams = { title: titleOf(added[0]) };
      text = `已锚定行程「${noteParams.title}」`;
    } else if (removed.length === 1) {
      noteType = 'anchor-cancel';
      noteParams = { title: titleOf(removed[0]) };
      text = `已取消锚定行程「${noteParams.title}」`;
    } else {
      noteType = 'anchor-update';
      noteParams = { added: String(added.length), removed: String(removed.length) };
      text = `锚定基准已更新（新增 ${noteParams.added}、取消 ${noteParams.removed}）`;
    }
    const sysMsg = {
      sessionId: sid,
      role: 'system',
      content: text,
      createdAt: new Date().toISOString(),
      localKey: `sys-${generateUUID()}`,
    } as ChatMessage;
    setMessages((prev) => {
      const rest = [...prev];
      rest.splice(Math.max(0, rest.length - 2), 0, sysMsg); // 本地前插至本轮 user 消息前
      return rest;
    });
    // CV-F4：类型化模板（type+params；服务端渲染消毒；本地文案逐字保留=双面一致）
    chatApi.appendSystemNote(sid, noteType, noteParams)
      .catch(() => { /* 落库失败不阻断（本地仍可见） */ });
    writeLastSentAnchor(sid, curr);
  };
  const modelDisplayName = useCallback((key: string) => {
    if (!key) return '智能默认';
    const m = chatModels?.find((x) => x.key === key);
    return m?.displayName || key;
  }, [chatModels]);
  // CT-B2（R1-b）：锚定同构——per-session 上次成功发送携带的锚定集（localStorage 持久化
  // =刷新/切会话零重放+判据连续；多标签页 last-writer-wins 与 B1 同口径披露）。
  const lastSentAnchorRef = useRef<Record<string, number[]>>({});
  useEffect(() => {
    try {
      const saved = localStorage.getItem(LAST_SENT_ANCHOR_KEY);
      if (saved) lastSentAnchorRef.current = JSON.parse(saved) as Record<string, number[]>;
    } catch {
      // localStorage 不可用=判据空（发送时按空基线处理，首次成功发送静默登记）
    }
  }, []);
  const writeLastSentAnchor = useCallback((sid: string, ids: number[]) => {
    lastSentAnchorRef.current = { ...lastSentAnchorRef.current, [sid]: ids };
    try {
      localStorage.setItem(LAST_SENT_ANCHOR_KEY, JSON.stringify(lastSentAnchorRef.current));
    } catch {
      // 仅内存判据
    }
  }, []);
  // M23（E1/E2）：会话锚定（per-turn truth 随消息发送；服务端存储仅恢复用）
  const anchor = useSessionAnchor(currentSessionId);
  const [anchorPanelOpen, setAnchorPanelOpen] = useState(false);
  const [pendingSuggestion, setPendingSuggestion] = useState<{ itineraryId: number; title: string } | null>(null);
  const [conflictNotice, setConflictNotice] = useState<{ preferredDestination: string; anchoredDestination: string; source?: string } | null>(null);
  const anchorState = anchor.stateOf(currentSessionId);

  // M28-2：锚定面板打开即回读校准——勾选状态以服务端真实锚定为准，
  // 消除任何来源的本地漂移（竞态/他端变更/乐观回滚残留）
  useEffect(() => {
    if (anchorPanelOpen && currentSessionId) {
      void anchor.load(currentSessionId);
    }
  }, [anchorPanelOpen, currentSessionId, anchor.load]);

  // M28-6：窗口重新聚焦（从行程详情/版本切换返回）时回读锚定——
  // 锚定标签行/面板中的行程标题与勾选态即时同步（标题重命名/版本切换联动）
  useEffect(() => {
    const onFocus = () => {
      if (currentSessionId) void anchor.load(currentSessionId);
    };
    window.addEventListener('focus', onFocus);
    return () => window.removeEventListener('focus', onFocus);
  }, [currentSessionId, anchor.load]);
  // M23c（E4）：本轮偏好标签（按会话隔离 + localStorage 持久化；不自动写长期画像）
  // M28-13：新会话（后端会话未创建，M6-50 首条消息才建）用 '__new__' 草稿键——
  // 发送前即可设定偏好；首条消息发送成功后迁移到真实 sid（可拓展："另开关联会话"
  // 复用同一草稿机制：新会话+预选锚定+预填偏好）
  const preference = useSessionPreference(currentSessionId);
  const prefDraftKey = currentSessionId ?? '__new__';
  const [prefPanelOpen, setPrefPanelOpen] = useState(false);
  const prefTags = preference.tagsOf(prefDraftKey);
  const prefTagTexts = Object.keys(prefTags).length;
  // M28-13：新会话锚定草稿——发送前预选基准行程（历史行程列表勾选）；
  // 首条消息携带 anchoredItineraryIds 发送，后端持久化为服务端锚定（ChatService
  // 消息携带锚定 replaceAnchors；自动锚定在用户显式预选时让位）
  const [draftAnchorIds, setDraftAnchorIds] = useState<number[]>([]);
  const [draftAnchorBriefs, setDraftAnchorBriefs] = useState<Record<number, { id: number; title: string }>>({});
  const effectiveAnchorIds = currentSessionId ? anchorState.ids : draftAnchorIds;
  const effectiveAnchorBriefs = currentSessionId
    ? anchorState.briefs : draftAnchorBriefs as never;

  /**
   * M28-13/M28-15：勾选锚定行程 → 拉行程详情自动填充本轮偏好标签（空值保留用户
   * 已设项）。异步回调用 currentSessionRef 取当下键 + mergeTags 基于最新值合并
   * （闭包里的 prefDraftKey/prefTags 在等待期间可能已过期——会话创建/其他写入）。
   */
  const fillPreferenceFromItinerary = (id: number, checked: boolean) => {
    if (!checked) return;
    itineraryApi.getById(id)
      .then((res) => {
        const d = res.data.data;
        if (!d) return;
        const key = currentSessionRef.current ?? '__new__';
        preference.mergeTags(key, (prev) => mergePreferenceFromItinerary(prev, d));
        setDraftAnchorBriefs((prev) => ({ ...prev, [id]: { id, title: d.title } }));
      })
      .catch(() => { /* 填充失败不影响勾选本身 */ });
  };

  const activeDraftKey = currentSessionId ?? '__new__';
  const input = drafts[activeDraftKey] ?? '';
  const currentStreamState = currentSessionId
    ? chatStream.streamStates[currentSessionId] : undefined;
  const currentSession = sessionList.sessions.find((s) => s.sessionId === currentSessionId);

  useEffect(() => {
    // BX-1f（F-6）：token 恢复完成前不判定——整页直达 /chat 首帧 isAuthenticated 尚为
    // 初始 false，旧逻辑此帧即回落首页（守卫竞态）
    if (authLoading) return;
    if (!isAuthenticated) {
      router.replace('/');
      return;
    }
    if (userId) sessionList.loadSessions();
  }, [userId, isAuthenticated, authLoading]);

  // CN-A4b：恢复校验（loadSessions 后 sessions 落地时运行）——uid 匹配但 sid 不在
  // 权威列表 → 清键；在列表且当前未选中会话 → 恢复选中（历史由既有 loadHistory
  // effect 按 currentSessionId 拉取）。列表为空（未加载完/真无会话）不动键。
  useEffect(() => {
    const saved = readActiveSession();
    if (!saved || userId == null || saved.uid !== userId) return;
    const list = sessionList.sessions ?? [];
    if (list.length === 0) return;
    if (!list.some((s) => s.sessionId === saved.sid)) {
      clearActiveSession();
      return;
    }
    if (!currentSessionId) setCurrentSessionId(saved.sid);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [userId, sessionList.sessions, currentSessionId]);

  useEffect(() => {
    // M6-59：离开新建会话后其乐观消息保护失效（late 响应由 currentSessionRef 归属校验兜底）
    if (currentSessionId && freshSessionRef.current
      && freshSessionRef.current !== currentSessionId) {
      freshSessionRef.current = null;
    }
    if (currentSessionId) loadHistory(currentSessionId);
  }, [currentSessionId]);

  // M5-1：同步当前会话到 ref，供异步历史响应做最终归属校验
  useEffect(() => {
    currentSessionRef.current = currentSessionId;
  }, [currentSessionId]);

  // M5-1：进入会话一屏直达底部；新消息时仅在接近底部才平滑滚动
  useEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    if (instantScrollRef.current) {
      instantScrollRef.current = false;
      el.scrollTo({ top: el.scrollHeight });
      nearBottomRef.current = true;
      setIsNearBottom(true);
      return;
    }
    if (nearBottomRef.current) {
      const reduced = prefersReducedMotion();
      el.scrollTo({ top: el.scrollHeight, behavior: reduced ? 'auto' : 'smooth' });
    }
  }, [messages, sending]);

  // M6-48：切换会话不再 abort 在途流（后端继续思考）——仅停止当前会话逐字揭示
  useEffect(() => {
    chatStream.stopRevealForSwitch();
  }, [currentSessionId]);

  // M28-10：路由切换（chat→itinerary 等）不再中断在途流——流状态已提升为
  // 模块级 store（useChatStream），组件卸载仅取消订阅；仅浏览器刷新/关闭
  // （连接随页面销毁）与用户主动停止会中断思考。
  useEffect(() => {
    if (!currentSessionId) return;
    // ① 离场期间已完成的轮次：补收尾（历史由 loadHistory effect 重拉，此处补
    //    偏好标签/锚定回读/询问卡/冲突卡/会话列表）
    const away = chatStream.takeAwayResult(currentSessionId);
    if (away && !away.handled) {
      sessionList.loadSessions();
      void anchor.load(currentSessionId);
      if (away.preferenceSync || away.anchorCleared) {
        // M28-17 + CW-F6：mergeTags 函数式读最新，并透传 done.anchorCleared 清会话 destination 标签
        preference.mergeTags(currentSessionId,
          (prev) => mergePreferenceSync(prev, { ...(away.preferenceSync ?? {}), anchorCleared: away.anchorCleared }));
      }
      if (away.suggestion?.type === 'ANCHOR_NEW_ITINERARY') {
        setPendingSuggestion({ itineraryId: away.suggestion.itineraryId, title: away.suggestion.title });
      }
      if (away.preferenceConflict) {
        setConflictNotice(away.preferenceConflict);
      }
    }
    // ② 当前会话仍有在途流（离场时发起）→ 恢复发送锁定，防重复发送；
    //    结束由下方 phase 监听解锁并补拉结果（发起实例的 setState 已随卸载失效）
    const phase = chatStream.streamStates[currentSessionId]?.phase;
    if (phase === 'thinking' || phase === 'streaming') {
      sendingRef.current = true;
      setSending(true);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentSessionId]);

  // M28-10：在途流结束（流态清除）→ 解除离场轮次的发送锁定；若结束的是
  // 离场发起的轮次（本实例 messages 为旧快照且消息 append 已失效），
  // 补拉历史并消费离场结果。本实例自己发起的轮次由 handleSend 的
  // finally 收尾（ownTurnDone 标记跳过，避免多余重拉丢 process 元数据）。
  const streamPhase = currentSessionId
    ? chatStream.streamStates[currentSessionId]?.phase : undefined;
  useEffect(() => {
    const wasActive = prevPhaseRef.current
      && prevPhaseRef.current !== 'idle'
      && (!streamPhase || streamPhase === 'idle')
      && !activeTurnRef.current
      && !ownTurnDoneRef.current;
    if (wasActive) {
      const sid = currentSessionRef.current;
      if (sid) {
        const away = chatStream.takeAwayResult(sid);
        if (away && !away.handled) {
          if (away.preferenceSync || away.anchorCleared) {
            // M28-17 + CW-F6：透传 anchorCleared
            preference.mergeTags(sid, (prev) => mergePreferenceSync(prev, { ...(away.preferenceSync ?? {}), anchorCleared: away.anchorCleared }));
          }
          if (away.suggestion?.type === 'ANCHOR_NEW_ITINERARY') {
            setPendingSuggestion({ itineraryId: away.suggestion.itineraryId, title: away.suggestion.title });
          }
          if (away.preferenceConflict) {
            setConflictNotice(away.preferenceConflict);
          }
        }
        void loadHistory(sid);
        sessionList.loadSessions();
        void anchor.load(sid);
      }
    }
    if ((!streamPhase || streamPhase === 'idle') && sendingRef.current && !activeTurnRef.current) {
      sendingRef.current = false;
      setSending(false);
    }
    ownTurnDoneRef.current = false;
    prevPhaseRef.current = streamPhase;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [streamPhase]);

  // B3/PE-05（F-26）：onScroll 经 rAF 节流，避免高频 setState
  const scrollRafRef = useRef<number | null>(null);
  const updateNearBottom = () => {
    if (scrollRafRef.current !== null) return;
    scrollRafRef.current = requestAnimationFrame(() => {
      scrollRafRef.current = null;
      const el = scrollRef.current;
      if (!el) return;
      const near = el.scrollHeight - el.scrollTop - el.clientHeight <= 40;
      nearBottomRef.current = near;
      setIsNearBottom(near);
    });
  };

  const loadHistory = async (sid: string) => {
    historySidRef.current = sid;
    try {
      // CX-D2：历史与中断首查并行发起（中断首查不再串行等待历史返回）；
      // 消费顺序保持：先做 history 三重守卫与 setMessages，再处理 interrupted
      // 结果（同样过守卫），兜底轮询启动条件在两者都到达后判定。
      const histPromise = chatApi.getHistory(sid);
      const turnPromise = chatApi.getLatestInterruptedTurn(sid);
      const res = await histPromise;
      if (historySidRef.current !== sid || currentSessionRef.current !== sid) return;
      // M6-59：新建会话已乐观显示用户消息——消费标记并跳过覆盖（响应被本次消费）
      if (freshSessionRef.current === sid) {
        freshSessionRef.current = null;
        return;
      }
      instantScrollRef.current = true;
      setMessages(res.data.data || []);
      // M6-47：刷新/切会话后恢复重试入口——浏览器刷新不会触发 handleStop
      // （无本地 key），统一由后端按"INTERRUPTED + 断点存在"权威查询
      turnPromise
        .then((statusRes) => {
          if (historySidRef.current !== sid || currentSessionRef.current !== sid) return;
          const d = statusRes.data.data;
          if (d?.resumable && d.clientMessageId) {
            setInterruptedMap((prev) => ({
              ...prev,
              [sid]: {
                clientMessageId: d.clientMessageId!,
                text: d.userMessage || '',
              },
            }));
            return;
          }
          // CW-F7（#140）：刷新竞态兜底——首查无中断且历史末条是用户消息时，
          // 短轮询 500ms×12 次（中断落库稍晚于历史返回）；可恢复即停；切会话/卸载即停
          const msgs = res.data.data || [];
          const last = msgs.length > 0 ? msgs[msgs.length - 1] : null;
          if (last?.role !== 'user') return;
          const controller = new AbortController();
          interruptPollControllerRef.current?.abort();
          interruptPollControllerRef.current = controller;
          let tries = 0;
          const timer = setInterval(async () => {
            if (controller.signal.aborted
              || historySidRef.current !== sid || currentSessionRef.current !== sid) {
              clearInterval(timer);
              return;
            }
            tries += 1;
            if (tries > 12) {
              clearInterval(timer);
              return;
            }
            try {
              const poll = await chatApi.getLatestInterruptedTurn(sid);
              if (controller.signal.aborted
                || historySidRef.current !== sid || currentSessionRef.current !== sid) {
                clearInterval(timer);
                return;
              }
              const pd = poll.data.data;
              if (pd?.resumable && pd.clientMessageId) {
                clearInterval(timer);
                setInterruptedMap((prev) => ({
                  ...prev,
                  [sid]: {
                    clientMessageId: pd.clientMessageId!,
                    text: pd.userMessage || '',
                  },
                }));
              }
            } catch {
              // 轮询失败静默（下一跳继续）
            }
          }, 500);
        })
        .catch(() => {});
    } catch {
      if (historySidRef.current !== sid || currentSessionRef.current !== sid) return;
      // M6-59：新建会话历史加载失败也不得清空已乐观显示的消息
      if (freshSessionRef.current === sid) {
        freshSessionRef.current = null;
        return;
      }
      instantScrollRef.current = true;
      setMessages([]);
    }
  };

  const handleNewSession = async () => {
    if (creatingRef.current) return;
    creatingRef.current = true;
    setCreatingSession(true);
    try {
      // M6-50：点击新会话不立即创建——进入"未创建"编辑态；
      // 首条消息真正发送时才调用后端创建并加入左侧列表
      setCurrentSessionId(null);
      clearActiveSession(); // CN-A4b：新会话清恢复键
      setMessages([]);
      historySidRef.current = null;
      instantScrollRef.current = true;
    } catch {
      // 纯本地状态切换，无后端调用
    } finally {
      creatingRef.current = false;
      setCreatingSession(false);
    }
  };

  /**
   * M4-9：带幂等键的发送——40904（同键处理中）3s 退避同键重试，最多 4 次尝试。
   * 兼容两种返回形态：HTTP 状态对齐（409 抛异常，err.response.data.code）与
   * 业务码双轨（200 + body.code）。M5-1：返回完整响应以消费 sessionTitle。
   */
  const sendMessageWithIdempotency = async (
    sid: string,
    text: string,
    key: string,
    model?: string,
  ): Promise<ChatResponse> => {
    const maxAttempts = 4;
    for (let attempt = 0; attempt < maxAttempts; attempt += 1) {
      try {
        const res = await chatApi.sendMessage(sid, text, key, model);
        if (res.data.code === 40904 && attempt < maxAttempts - 1) {
          await new Promise((r) => setTimeout(r, 3000));
          continue;
        }
        if (res.data.code !== 200) {
          throw new Error(res.data.message || `发送失败(${res.data.code})`);
        }
        return res.data.data;
      } catch (err: unknown) {
        const code = httpErrorCode(err);
        if (code === 40904 && attempt < maxAttempts - 1) {
          await new Promise((r) => setTimeout(r, 3000));
          continue;
        }
        throw err;
      }
    }
    throw new Error('发送超时，请稍后重试');
  };

  /**
   * 发送编排（M4-9/M5-1/M6 系列语义保留）。
   * B3/09 C-04：新增 asNew 模式——retrySid + asNew=true 表示"以既有会话发起一轮全新发送"
   * （重新生成/编辑重发）：乐观追加 user 消息 + 清旧断点 + 全新 clientMessageId（新轮次，
   * 非断点续跑，历史不删改）。retryKey 传入时也不作幂等续跑使用（asNew 固定生成新键）。
   */
  const handleSend = async (
    retrySid?: string,
    retryText?: string,
    retryKey?: string,
    asNew = false,
  ) => {
    const isRetry = retrySid != null && !asNew;
    const text = retrySid != null ? retryText! : input.trim();
    if (!text || sendingRef.current || creatingRef.current) return;

    // G-4：前端输入护栏——长度/垃圾/违禁一次检查（非重试路径才拦截，重试放行）
    if (!isRetry) {
      const guard = guardInput(text);
      if (!guard.ok) {
        toast.warning(guard.reason);
        return;
      }
    }

    const hadNoSession = !isRetry && !currentSessionId;

    // M5-1：初始界面直接发送 → 自动创建会话并进入
    let sid = retrySid != null ? retrySid : currentSessionId;
    if (!sid && !isRetry) {
      creatingRef.current = true;
      setCreatingSession(true);
      try {
        sid = await sessionList.createSession();
        if (!sid) return;
        // M6-59：标记新建会话——本次发送的乐观消息优先，历史空响应不得覆盖
        freshSessionRef.current = sid;
        // M6-50/M6-60：标记为"首条消息中创建"——完成后再刷新权威列表（标题后端联动）；
        // 会话已由 createSession 立即加入左侧列表，思考期间可切走再点回
        setCurrentSessionId(sid);
        writeActiveSession(sid, userId ?? null); // CN-A4b：首条消息建会话成功即写恢复键
        setMessages([]);
        historySidRef.current = null;
        instantScrollRef.current = true;
      } finally {
        creatingRef.current = false;
        setCreatingSession(false);
      }
    }

    // CT-B1（R1-a）：发送时模型差分（guard 已过+sid 已定）——与该会话上次成功发送的
    // 模型不同 → ephemeral 横幅 5s 自清；写回只在成功收尾（停止/错误/handled 轮不写回）
    const prevSentModel = lastSentModelRef.current[sid!];
    if (prevSentModel !== undefined && prevSentModel !== modelPref.model) {
      setModelSwitchNotice({ from: prevSentModel, to: modelPref.model, sid: sid! });
      if (modelSwitchTimerRef.current !== undefined) window.clearTimeout(modelSwitchTimerRef.current);
      modelSwitchTimerRef.current = window.setTimeout(() => setModelSwitchNotice(null), 5000);
    }

    // M6-36：发起新消息 → 清除该会话旧断点（重试按钮永久消失）
    if (!isRetry) {
      const prevTurn = interruptedRef.current[sid!];
      if (prevTurn) {
        setInterruptedMap((prev) => {
          const next = { ...prev };
          delete next[sid!];
          return next;
        });
        chatApi.clearBreakpoint(sid!, prevTurn.clientMessageId).catch(() => {});
      }
    }

    if (!isRetry) {
      const userMsg: ChatMessage = {
        sessionId: sid!,
        role: 'user',
        content: text,
        createdAt: new Date().toISOString(),
        localKey: `u-${crypto.randomUUID()}`,
      };
      // M5-1：使新建会话的 getHistory 空响应失效，避免覆盖乐观追加的用户消息
      historySidRef.current = null;
      setMessages((prev) => [...prev, userMsg]);
      setDrafts((prev) => {
        const next = { ...prev };
        delete next[sid!];
        if (hadNoSession) delete next.__new__;
        return next;
      });
    }
    sendingRef.current = true;
    setSending(true);
    // M28-10：本轮在途期间锁定约束类交互（锚定/偏好标签不可改），先收起面板
    setAnchorPanelOpen(false);
    setPrefPanelOpen(false);
    chatStream.setStreamState(sid!, (s) => ({
      ...s,
      phase: 'thinking',
      thinkingLines: [{ stage: '', message: '已收到，Agent 正在思考…', ts: Date.now() }], // CV-direct（#54）：种子行带真实时间戳——ts=0 使 thinking-stage 基准不前推，下一行耗时=Date.now()
      streamingText: '',
    }));
    turnStartRef.current = Date.now();

    // M4-9：消息幂等键——超时/40904 重试携带同键，杜绝重复追加/双跑
    const clientMessageId = isRetry ? retryKey! : crypto.randomUUID();
    activeTurnRef.current = { sid: sid!, key: clientMessageId, text };
    try {
      // M6：优先 SSE 流式；失败自动回退 JSON 端点
      // CW 审计修复：过滤空串/空数组偏好键（如 anchorCleared 置空 destination=""），防触发后端 @Size(min=2) 400 导致假 stream-to-json 回退
      const cleanedPrefs = Object.fromEntries(
        Object.entries(prefTags).filter(([, v]) =>
          v !== undefined && v !== null && v !== '' && !(Array.isArray(v) && v.length === 0)),
      );
      const streamed = await chatStream.sendStreamWithRetry(
        sid!, text, clientMessageId, modelPref.model, effectiveAnchorIds,
        Object.keys(cleanedPrefs).length > 0 ? cleanedPrefs : undefined);
      // M23（P-D）：AI 生成新规划且会话无可选规划 → 询问是否加入（done.suggestion）
      if (streamed.suggestion && streamed.suggestion.type === 'ANCHOR_NEW_ITINERARY') {
        setPendingSuggestion({
          itineraryId: streamed.suggestion.itineraryId,
          title: streamed.suggestion.title,
        });
      }
      // M28-4/M28-13/M28-16：新会话首条消息成功——草稿偏好迁移到真实 sid（仅当
      // 草稿非空）；预选锚定已随后端消息携带持久化（ChatService replaceAnchors）
      if (hadNoSession) {
        if (Object.keys(prefTags).length > 0) {
          preference.setTags(sid!, prefTags);
        }
        preference.clear('__new__');
        setDraftAnchorIds([]);
        setDraftAnchorBriefs({});
      }
      // M26-F3/M28-17：本轮有效约束回写 → 偏好标签动态同步。必须用 mergeTags
      // 函数式读最新值——此前 tagsOf(sid!) 读的是发送帧的旧闭包（当时迁移刚调度、
      // sid 键尚不存在），merge({}, sync) 会把上面刚迁移的用户设置（party/interests）
      // 整个覆盖丢失（2026-09-08 实测：localStorage 只剩 destination/days/startDate）
      if (streamed.preferenceSync || streamed.anchorCleared) {
        preference.mergeTags(sid!, (prev) =>
          mergePreferenceSync(prev, { ...(streamed.preferenceSync ?? {}), anchorCleared: streamed.anchorCleared }));
      }
      // M28-4：冲突卡接线（M25 遗留缺口：done.preferenceConflict 此前从未落到状态，卡片为死 UI）
      if (streamed.preferenceConflict) {
        setConflictNotice(streamed.preferenceConflict);
      }
      // M28-4：done 后回读锚定——会话首个行程已服务端自动锚定，标签行/面板勾选即时可见
      void anchor.load(sid!);
      invalidateSwr('itinerary:'); // AW-9：本轮可能产出新行程/更新约束——跨页行程缓存失效
      if (streamed.handled) return; // M10-1b：40303 已在 hook 内完成提示与气泡
      // BX-1d（F-3）：取消轮空气泡守卫——停止后流以空文本收尾（graceful abort 形态）
      // 不得追加空气泡，复用既有"执行已中断+重试"中断态（值形状同 handleStop）。
      // stopRequestedRef 在此只读不清除，由既有 finally 统一复位。
      if (!streamed.text && stopRequestedRef.current) {
        setInterruptedMap((prev) => ({
          ...prev,
          [sid!]: { clientMessageId, text },
        }));
        return;
      }
      // BY-4a（停止竞态收尾）：停止已置位但流实际带文本收尾（abort 晚于 done 帧的竞态）
      // → 正常气泡照建，残留中断标记一并清除（无双态：中断标记与正常气泡并存即 UI 矛盾）
      if (stopRequestedRef.current && streamed.text) {
        setInterruptedMap((prev) => {
          if (!(sid! in prev)) return prev; // 无标记=引用保持零渲染扰动
          const { [sid!]: _cleared, ...rest } = prev;
          return rest;
        });
      }
      const stages = chatStream.getThinkingLines(sid!);
      const aiMsg: ChatMessage = {
        sessionId: sid!,
        role: 'assistant',
        content: streamed.text,
        createdAt: new Date().toISOString(),
        localKey: `a-${clientMessageId}`,
        tokens: streamed.tokens,
        fallbackReason: streamed.fallbackReason, // CS-C3：done 帧兜底归因（气泡尾部 subdued 行）
        process: {
          stages: stages.length > 0
            ? stages
            : [{ stage: '', message: '已收到，Agent 正在思考…', ts: 0 }], // CR-A3：ThinkingLine 归一
          elapsedMs: Date.now() - turnStartRef.current,
        },
      };
      appendAssistantOrNotify(sid!, aiMsg);
      // CT-B1/CT-B2：成功收尾才写回判据与发条（停止轮 stopRequestedRef 未清=不写回不发条）
      if (!stopRequestedRef.current) {
        writeLastSentModel(sid!, modelPref.model);
        emitAnchorChangeNoteIfDiffed(sid!);
      }
      if (streamed.sessionTitle) {
        sessionList.updateSessionTitle(sid!, streamed.sessionTitle);
      }
      clearInterruptedTurn(sid!); // CV-A7（操作4）：SSE 正常完成=重试成功点，清中断卡
    } catch (err: unknown) {
      if (isAbortError(err)) return; // 主动取消（切换会话/卸载）
      // CR-A7/E-183：停止轮禁 JSON 重试+禁泛化兜底文案（五分支矩阵终局锁；中断卡由
      // confirmStopTurn/getLatestInterruptedTurn 承载——所有后续分支前置分流）
      if (stopRequestedRef.current) {
        return;
      }
      const errCode = httpErrorCode(err);
      if (errCode === ERROR_CODE.SESSION_BUSY_CONCURRENT) { // 40906：后端唯一语义="轮次中断"（会话并发无生产者）——CV-A7 文案纠正
        toast.info('轮次已中断，可重试');
        return;
      }
      const code = httpErrorCode(err);
      // CP-D3①（F-2）：停止轮/拦截轮文案分流（禁共用泛化错误文案——CO E2E F-2 判例）：
      // 停止竞态已由上方 E-183 前置守卫分流（原内嵌 stopRequestedRef 检查冗余删除）；
      // 拦截轮（40308 注入/40305 毒性）=「内容包含违规内容已拦截」
      // CS-C3④：修复嵌套错位——拦截分支原误嵌 MODEL_NOT_FOUND 块内永不生效；现并列前置
      //（toast 用集中码表 FALLBACK_REASON_TEXT.SAFETY_BLOCKED，气泡不再走"抱歉"兜底）
      const interceptCode = httpErrorCode(err);
      if (interceptCode === ERROR_CODE.GUARD_INJECTION_BLOCKED || interceptCode === ERROR_CODE.CONTENT_BLOCKED) {
        toast.error(FALLBACK_REASON_TEXT.SAFETY_BLOCKED);
        return;
      }
      // M7 Batch 3：所选模型不可用 → 提示并回退智能默认（不重复尝试同模型）
      if (code === ERROR_CODE.MODEL_NOT_FOUND) {
        toast.error('所选模型不可用，已切换回智能默认');
        setModelSwitchNotice(null); // CT-B1：防"已切换到 B"横幅与"B 不可用已回退"toast 并存
        modelApi.invalidate(); // CX-D9：清单缓存先失效——TTL 内 list() 会取回含新注册表的最新清单
        modelPref.select('');
        return;
      }
      if (code === ERROR_CODE.MESSAGE_PROCESSING) {
        toast.error('发送超时，请稍后重试');
        const fallbackMsg: ChatMessage = {
          sessionId: sid!,
          role: 'assistant',
          content: '抱歉，处理您的请求时出现错误，请稍后重试。',
          localKey: `a-${crypto.randomUUID()}`,
        };
        appendAssistantOrNotify(sid!, fallbackMsg);
      } else {
        try {
          const data = await sendMessageWithIdempotency(
            sid!, text, clientMessageId, modelPref.model);
          const aiMsg: ChatMessage = {
            sessionId: sid!,
            role: 'assistant',
            content: data.response,
            tokens: data.tokens,
            itineraryId: data.itineraryId,
            fallbackReason: 'stream-to-json', // CV-A7（#65）：传输路径本地标记（气泡 data-stream-path="json"）
            localKey: `a-${clientMessageId}`,
          };
          // AW-2：JSON 回退路径补齐 SSE done 副作用——锚定回读（服务端自动锚定已落库，
          // 回读即面板勾选）+ 本轮偏好标签合并（此前仅 SSE 路径消费，回退即断链）
          if (data.preferenceSync) {
            preference.mergeTags(sid!, (prev) => mergePreferenceSync(prev, data.preferenceSync!));
          }
          void anchor.load(sid!);
          invalidateSwr('itinerary:'); // AW-9：JSON 回退轮同样失效跨页行程缓存
          // CV-H8a slice four: stream-to-json fallback visibility report (fire-and-forget)
          reportClientEvent({ type: 'stream-to-json' }).catch(() => undefined);
          appendAssistantOrNotify(sid!, aiMsg);
          // CV-A7（#65）：回退可见性——系统提示（本地可见，不入历史；开关回退面）
          if (STREAM_FALLBACK_NOTICE_ENABLED) {
            setMessages((prev) => {
              if (prev.some((m) => m.localKey === `sys-fallback-${clientMessageId}`)) return prev;
              return [...prev, {
                sessionId: sid!,
                role: 'system',
                content: '流式连接不可用，已切换为一次性返回',
                createdAt: new Date().toISOString(),
                localKey: `sys-fallback-${clientMessageId}`,
              } as ChatMessage];
            });
          }
          writeLastSentModel(sid!, modelPref.model); // CT-B1：JSON 回退成功收尾写回
          emitAnchorChangeNoteIfDiffed(sid!); // CT-B2：JSON 回退路径同构发条
          if (data.sessionTitle) {
            sessionList.updateSessionTitle(sid!, data.sessionTitle);
          }
          clearInterruptedTurn(sid!); // CV-A7（操作4）：重试成功后才清中断卡
        } catch (jsonErr: unknown) {
          toast.error('发送失败: ' + getErrorMessage(jsonErr));
          const fallbackMsg: ChatMessage = {
            sessionId: sid!,
            role: 'assistant',
            content: '抱歉，处理您的请求时出现错误，请稍后重试。',
            localKey: `a-${crypto.randomUUID()}`,
          };
          appendAssistantOrNotify(sid!, fallbackMsg);
        }
      }
    } finally {
      // M28-10：本实例轮次结束标记（phase 监听据此跳过离场补拉分支）
      ownTurnDoneRef.current = true;
      sendingRef.current = false;
      setSending(false);
      chatStream.clearStream(sid!);
      stopRequestedRef.current = false;
      activeTurnRef.current = null;
    }
  };

  // CP-A6（F-1 Fix6）：刷新/关页场景 sendBeacon interrupt——pagehide 非 bounce（persisted=
  // true 即 bfcache 回场态不发）；在途轮存在才发；beacon 失败静默 best-effort（A1 写回终检兜底）
  useEffect(() => {
    const onPageHide = (e: PageTransitionEvent) => {
      if (e.persisted) return;
      const sid = currentSessionId;
      const turn = activeTurnRef.current ?? chatStream.getActiveTurn();
      if (!sid || !sendingRef.current || !turn) return;
      chatApi.interruptTurnBeacon(sid, turn.key);
    };
    window.addEventListener('pagehide', onPageHide);
    return () => window.removeEventListener('pagehide', onPageHide);
  }, [currentSessionId]);

  /** M6-36：停止当前思考/回复 → 显示“执行已中断”+ 重试按钮；CP-A3：确认式下发
   *  （await+重试 500ms×3 指数退避+状态回查；确认失败 toast——禁 fire-and-forget 吞失败） */
  const handleStop = async () => {
    const sid = currentSessionId;
    // CN-A4b：本实例 ref 为空（刷新/重挂载恢复场景）→ 回退模块级在途档案
    const turn = activeTurnRef.current ?? chatStream.getActiveTurn();
    if (!sid || !sendingRef.current || !turn) return;
    stopRequestedRef.current = true;
    chatStream.abortStream();
    chatStream.clearStreamState(sid);
    setInterruptedMap((prev) => ({
      ...prev,
      [sid]: { clientMessageId: turn.key, text: turn.text },
    })); // CP-A3：本地中断态立即置（UI 不等网络）
    // 后端：PENDING → INTERRUPTED + 中断标记（确认式：interrupt 重试+getTurnStatus 终态回查）
    const { confirmed, status } = await chatApi.confirmStopTurn(sid, turn.key);
    if (confirmed) {
      // CP-A3：确认后本地态对齐——FAILED=终态不可重试→清“已中断”卡；INTERRUPTED=保留重试入口
      setInterruptedMap((prev) => reconcileStopLocalState(prev, sid, status, true));
      // CV-A7（#55 收尾）：停止晚于后端完成（COMPLETED=终态）→ 重拉会话历史，
      // 使已落库回答立即显示（不再停留在流式 abort 后的残缺态）
      if (status === 'COMPLETED') {
        void loadHistory(sid);
      }
    } else {
      toast.error('停止未确认，行程可能继续生成');
    }
  };

  /** CV-A7（操作4）：中断卡改"重试成功后才清"——SSE done 与 JSON 回退成功点调用
   *  （重试失败时卡保留=仍可再试；ref 与 map 双清防陈旧重试入口） */
  const clearInterruptedTurn = (sid: string) => {
    delete interruptedRef.current[sid];
    setInterruptedMap((prev) => {
      const next = { ...prev };
      delete next[sid];
      return next;
    });
  };

  /** M6-36：重试——同一幂等键续跑（后端有断点快照则跳过步骤 3~7） */
  const handleRetry = (sid: string) => {
    const turn = interruptedRef.current[sid];
    if (!turn) return;
    // CV-A7（操作4）：重试前不再清中断卡（失败仍可再试）；成功后 clearInterruptedTurn 清
    handleSend(sid, turn.text, turn.clientMessageId);
  };

  /** B3/09 C-04：重新生成——对最后一条 assistant 回复，以同文本发起新轮次（新 key，历史不删改）。
   *  经 handleSendRef 调用最新 handleSend，避免 useCallback 捕获过期 modelPref（R11）。 */
  const handleSendRef = useRef(handleSend);
  useEffect(() => {
    handleSendRef.current = handleSend;
  });

  const handleRegenerate = useCallback((sid: string) => {
    const list = messagesRef.current;
    const lastUser = [...list].reverse().find((m) => m.role === 'user');
    if (!lastUser) return;
    handleSendRef.current(sid, lastUser.content, undefined, true);
  }, []);

  /** B3/09 C-04：编辑并重发——user 消息编辑后以新文本发起新轮次（原消息与历史不删改） */
  const handleEditResend = useCallback((text: string) => {
    const sid = currentSessionRef.current;
    if (!sid) return;
    handleSendRef.current(sid, text, undefined, true);
  }, []);

  /** M4-9：显式结束会话（归档+收口摘要；不挂 beforeunload——刷新会误归档） */
  const handleCloseSession = async (sid: string) => {
    const closed = await sessionList.closeSession(sid);
    if (!closed) return;
    setDrafts((prev) => {
      const next = { ...prev };
      delete next[sid];
      return next;
    });
    if (currentSessionId === sid) {
      historySidRef.current = null;
      setCurrentSessionId(null);
      clearActiveSession(); // CN-A4b：关闭当前会话清恢复键
      setMessages([]);
    }
  };

  // M6-48：点进会话 → 红点消失
  const handleSelectSession = (sid: string) => {
    setCurrentSessionId(sid);
    writeActiveSession(sid, userId ?? null); // CN-A4b：写恢复键
    setCompletedTurns((prev) => {
      const next = { ...prev };
      delete next[sid];
      return next;
    });
    setDrawerOpen(false);
  };

  // B3/09 C-01：textarea 自动增高（1~8 行）
  useEffect(() => {
    const el = textareaRef.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, 192)}px`;
  }, [input]);

  // B3/09 C-06：推荐提示词——填充草稿不发送
  const applySuggestion = (prompt: string) => {
    setDrafts((prev) => ({ ...prev, [activeDraftKey]: prompt }));
    textareaRef.current?.focus();
  };

  if (sessionList.loading) {
    return (
      <div className="space-y-4">
        <Skeleton className="h-10 w-40" />
        <Skeleton className="h-64 w-full" />
      </div>
    );
  }

  const streaming = currentStreamState?.phase === 'thinking'
    || currentStreamState?.phase === 'streaming';

  return (
    <div className="flex h-[calc(100vh-8rem)] gap-4">
      {/* 会话列表侧栏（MI-7b：桌面侧栏+窄屏抽屉双形态抽出，状态留容器） */}
      <SessionListSidebar
        sessionList={sessionList}
        streamStates={chatStream.streamStates}
        currentSessionId={currentSessionId}
        creatingSession={creatingSession}
        completedTurns={completedTurns}
        onNewSession={handleNewSession}
        onSelect={handleSelectSession}
        onEnterSelect={(sid) => {
          setCurrentSessionId(sid);
          writeActiveSession(sid, userId ?? null); // CN-A4b：写恢复键
        }}
        onCloseSession={handleCloseSession}
        drawerOpen={drawerOpen}
        onCloseDrawer={() => setDrawerOpen(false)}
      />

      {/* 消息区（C1 参考稿对齐：去卡片化，平铺在页面背景上） */}
      <div className="flex-1 flex flex-col overflow-hidden">
        {/* R2/C-2：会话头部纯展示组件 */}
        <ChatHeader
          title={currentSession?.title ?? '新会话'}
          streaming={streaming}
          onOpenDrawer={() => setDrawerOpen(true)}
        />

        <div className="relative flex-1 overflow-hidden">
          <div
            ref={scrollRef}
            onScroll={updateNearBottom}
            className="relative h-full overflow-y-auto py-4 pl-9 pr-4 space-y-5"
          >
            <MessageStreamWrapper
              messages={messages}
              currentSessionId={currentSessionId}
              currentStreamState={currentStreamState}
              interruptedTurns={interruptedTurns}
              applySuggestion={applySuggestion}
              handleRegenerate={handleRegenerate}
              handleEditResend={handleEditResend}
              handleRetry={handleRetry}
            />
            <div ref={messagesEndRef} />
          </div>

          {/* C1：左缘记录式滚动条（悬停才可滑动；刻度悬停显示该轮内容预览） */}
          <TurnScrollbar containerRef={scrollRef} messages={messages} />

          {/* M5-1 + C1：非底部时显示圆形回底按钮（参考稿 ↓ 圆钮样式） */}
          {!isNearBottom && (
            <button
              type="button"
              onClick={() => {
                const el = scrollRef.current;
                if (el) {
                  el.scrollTo({ top: el.scrollHeight });
                  updateNearBottom();
                }
              }}
              aria-label="回到底部"
              className="absolute bottom-3 left-1/2 -translate-x-1/2 z-10 flex h-9 w-9 items-center justify-center rounded-full border border-line bg-surface text-ink-secondary shadow-1 transition-colors hover:text-ink animate-rise focus-ring"
            >
              <ArrowDown className="h-4 w-4" />
            </button>
          )}
        </div>

        {/* 输入区（MI-7：装配块抽为 composer-area-wrapper——状态留容器、props 下传，沿用一轮拆分模式；
            模型选择语义不变：localStorage travel.model / dropUp / 40005 拦截，R11） */}
        <ComposerAreaWrapper
          input={input}
          quotaRefreshKey={messages.length}
          onInputChange={(v) => setDrafts((prev) => ({ ...prev, [activeDraftKey]: v }))}
          onSend={() => handleSend()}
          onStop={handleStop}
          showStop={
            sending
            && (activeTurnRef.current ?? chatStream.getActiveTurn())?.sid === currentSessionId
            && currentStreamState?.phase === 'thinking'
          }
          canSend={!!input.trim() && !sending && !creatingSession}
          sending={sending}
          currentSessionId={currentSessionId}
          modelPref={modelPref}
          anchorPanelOpen={anchorPanelOpen}
          onToggleAnchorPanel={() => setAnchorPanelOpen((v) => !v)}
          onRequestCloseAnchorPanel={() => setAnchorPanelOpen(false)}
          effectiveAnchorIds={effectiveAnchorIds}
          effectiveAnchorBriefs={effectiveAnchorBriefs}
          anchorState={anchorState}
          draftAnchorIds={draftAnchorIds}
          setDraftAnchorIds={setDraftAnchorIds}
          currentSessionRef={currentSessionRef}
          setMessages={setMessages}
          fillPreferenceFromItinerary={fillPreferenceFromItinerary}
          anchor={anchor}
          prefPanelOpen={prefPanelOpen}
          onTogglePrefPanel={() => setPrefPanelOpen((v) => !v)}
          onRequestClosePrefPanel={() => setPrefPanelOpen(false)}
          prefTags={prefTags}
          prefDraftKey={prefDraftKey}
          onPreferenceTagsChange={(t) => preference.setTags(prefDraftKey, t)}
          onRemovePreferenceTag={(key) => {
            if (currentSessionId) {
              const next = { ...prefTags } as Record<string, unknown>;
              delete next[key];
              preference.setTags(currentSessionId ?? prefDraftKey, next as typeof prefTags);
            }
          }}
          textareaRef={textareaRef}
        />
        {/* CT-B1（R1-a）：模型切换发送时提示（ephemeral 5s 自清；sid 匹配才显示；不落库不进 SYSTEM 消息） */}
        {modelSwitchNotice && modelSwitchNotice.sid === currentSessionId && (
          <div className="mx-2 mb-2 flex items-center gap-2 rounded-lg border border-sky-500/40 bg-sky-500/5 px-3 py-2 text-sm">
            <span className="min-w-0 flex-1">
              {`本轮模型：${modelDisplayName(modelSwitchNotice.from)} → ${modelDisplayName(modelSwitchNotice.to)}`}
            </span>
            <Button variant="ghost" size="sm" onClick={() => setModelSwitchNotice(null)}>知道了</Button>
          </div>
        )}
        {/* M27（S6）：偏好-锚定冲突处理卡（M25 提示条升级：按偏好=解除锚定 / 保留=按锚定继续） */}
        {conflictNotice && (
          <div className="mx-2 mb-2 flex flex-wrap items-center gap-2 rounded-lg border border-amber-500/40 bg-amber-500/5 px-3 py-2 text-sm">
            <span className="min-w-0 flex-1">
              {conflictNotice.source === 'itinerary'
                ? `偏好目的地「${conflictNotice.preferredDestination}」与当前会话行程（${conflictNotice.anchoredDestination}）不一致，本轮沿用会话行程；如需切换请按偏好重新规划`
                : `本轮按偏好目的地「${conflictNotice.preferredDestination}」处理（锚定行程目的地：${conflictNotice.anchoredDestination}）`}
            </span>
            <Button
              variant="secondary"
              size="sm"
              title={conflictNotice.source === 'itinerary'
                ? '按偏好目的地生成新的规划（预填输入，可修改后发送）'
                : '解除当前锚定，后续轮次按偏好目的地重新规划'}
              onClick={() => {
                if (conflictNotice.source === 'itinerary' && anchorState.ids.length === 0) {
                  // 无锚定（会话行程场景）：预填一条新规划请求，用户确认后发送
                  const prompt = `帮我规划${conflictNotice.preferredDestination}行程`;
                  setDrafts((prev) => ({ ...prev, [activeDraftKey]: prompt }));
                  textareaRef.current?.focus();
                } else if (currentSessionId) {
                  void anchor.clear(currentSessionId).then(() => {
                    toast.success('已解除锚定，后续将按偏好目的地规划');
                    anchor.load(currentSessionId);
                  });
                }
                setConflictNotice(null);
              }}
            >
              按偏好规划
            </Button>
            <Button variant="ghost" size="sm" onClick={() => setConflictNotice(null)}>
              保留锚定
            </Button>
          </div>
        )}
        {/* M23（P-D）：锚定询问确认卡片（确定性 done.suggestion，非 LLM 问句） */}
        {pendingSuggestion && (
          <div className="mx-2 mb-2 flex items-center gap-2 rounded-lg border border-brand/40 bg-brand/5 px-3 py-2 text-sm">
            <span className="min-w-0 flex-1 truncate">
              是否将「{pendingSuggestion.title}」加入本会话作为基准规划？
            </span>
            <Button
              size="sm"
              onClick={() => {
                if (currentSessionId) {
                  void anchor
                    .toggle(currentSessionId, pendingSuggestion.itineraryId)
                    .then(() => anchor.load(currentSessionId));
                }
                setPendingSuggestion(null);
              }}
            >
              加入
            </Button>
            <Button variant="ghost" size="sm" onClick={() => setPendingSuggestion(null)}>
              暂不
            </Button>
          </div>
        )}
      </div>
    </div>
  );
}

export default function ChatPage() {
  return <ChatContent />;
}
