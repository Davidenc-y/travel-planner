package com.agentic.framework.stream.cancellation;

import reactor.core.Disposable;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * M6-40：单轮次取消令牌（协作式取消）。
 *
 * <p>取消路径：SSE 断开 / 用户停止 / 新消息终止 → {@link #cancel()}（置位并
 * dispose 已注册的响应式订阅）；执行侧在节点边界调用 {@link #throwIfCancelled()}。
 * {@link #NOOP} 用于无取消语义的调用点（如测试/非聊天链路）。</p>
 */
public class TurnCancellation {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TurnCancellation.class);

    /** CW-A4：取消钩子表（cancel() CAS 成功后逐个执行；NOOP 永不触发）。 */
    private final java.util.List<Runnable> cancelHooks = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** CV-A1（E-188）：尝试身份未知（含旧调用点未携带身份的过渡形态），作通配处理 */
    public static final long ATTEMPT_UNKNOWN = 0L;

    /** 永不取消的空实现（无取消语义调用点/测试用） */
    public static final TurnCancellation NOOP = new TurnCancellation(null) {
        @Override
        public boolean cancel() {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public void setDisposable(Disposable d) {
            // no-op
        }

        @Override
        public void attachExternalCancelCheck(Supplier<Boolean> check) {
            // no-op
        }

        @Override
        public void throwIfCancelled() {
            // no-op
        }

        @Override
        public void addCancelHook(Runnable hook) {
            // CW 审计修复：全局静态 NOOP 永不取消，禁止向其 cancelHooks 追加闭包防内存泄漏
        }
    };

    /** M6-42：所属轮次的 clientMessageId（可空；用于 TokenUsageInterceptor 取消短路） */
    private final String clientMessageId;
    /** CV-A1（E-188）：尝试身份（同 cmid 的新尝试=新令牌；取消须校验身份） */
    private final long attemptEpoch;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicReference<Disposable> disposable = new AtomicReference<>();
    /**
     * M6-44：外部权威取消检查（跨实例 Redis 标记兜底），由 ChatService.runStream
     * 注册时挂载；null 表示无外部检查（测试/非聊天链路）。Redis 抖动时保守放行。
     */
    private volatile Supplier<Boolean> externalCancelCheck;

    public TurnCancellation() {
        this(null, ATTEMPT_UNKNOWN);
    }

    public TurnCancellation(String clientMessageId) {
        this(clientMessageId, ATTEMPT_UNKNOWN);
    }

    /** CV-A1：完整尝试身份构造 */
    public TurnCancellation(String clientMessageId, long attemptEpoch) {
        this.clientMessageId = clientMessageId;
        this.attemptEpoch = attemptEpoch;
    }

    public String clientMessageId() {
        return clientMessageId;
    }

    /** CV-A1（E-188）：本令牌携带的尝试身份 */
    public long attemptEpoch() {
        return attemptEpoch;
    }

    /**
     * CV-A1（E-188）：尝试身份匹配——cm 相等，且任一方身份未知（&lt;=0）视为通配，
     * 双方已知则须全等（防异尝试令牌被误停）。
     */
    public boolean matches(String cm, long epoch) {
        return cm != null && cm.equals(this.clientMessageId)
                && (epoch <= 0 || attemptEpoch <= 0 || epoch == attemptEpoch);
    }

    /**
     * CW-A4 + CW 审计修复：注册取消钩子（如 TaskCtx::cancelAll）。
     * 若注册时取消已发生（竞态窗口），立即同步执行一次以保证不漏触发；否则在首次 cancel() 时执行。
     */
    public void addCancelHook(Runnable hook) {
        if (hook == null) {
            return;
        }
        if (cancelled.get()) {
            try {
                hook.run();
            } catch (Throwable t) {
                log.warn("[TurnCancellation] late cancel hook failed: {}", t.getMessage());
            }
            return;
        }
        cancelHooks.add(hook);
        // 双检竞态：add 与 cancel() 并发完成时若此时已取消且钩子仍在队列中，移除并立即执行一次
        if (cancelled.get() && cancelHooks.remove(hook)) {
            try {
                hook.run();
            } catch (Throwable t) {
                log.warn("[TurnCancellation] raced cancel hook failed: {}", t.getMessage());
            }
        }
    }

    /** 首次调用返回 true；同时 dispose 已注册订阅（响应式取消沿 Flux 上传） */
    public boolean cancel() {
        boolean first = cancelled.compareAndSet(false, true);
        Disposable d = disposable.get();
        if (d != null) {
            d.dispose();
        }
        if (first) {
            for (Runnable hook : cancelHooks) {
                try {
                    hook.run();
                } catch (Throwable t) {
                    log.warn("[TurnCancellation] cancel hook failed: {}", t.getMessage());
                }
            }
        }
        return first;
    }

    public boolean isCancelled() {
        if (cancelled.get()) {
            return true;
        }
        Supplier<Boolean> check = externalCancelCheck;
        if (check == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(check.get());
        } catch (Exception e) {
            // 权威检查（Redis GET）抖动时保守放行：本地取消已覆盖同实例，
            // 误停正常轮次比在途单节点跑完更糟
            return false;
        }
    }

    /**
     * M6-44：挂载外部权威取消检查（通常为 Redis {ns}:chat:interrupt:* 标记查询）。
     * 幂等可重复挂载；已取消时无需处理（下一次检查立即命中）。
     */
    public void attachExternalCancelCheck(Supplier<Boolean> check) {
        this.externalCancelCheck = check;
    }

    /** 注册可取消订阅；若取消已发生则立即 dispose（竞态安全） */
    public void setDisposable(Disposable d) {
        if (d == null) {
            return;
        }
        disposable.set(d);
        if (cancelled.get()) {
            d.dispose();
        }
    }

    /** 节点边界检查：命中取消抛 TurnInterruptedException */
    public void throwIfCancelled() {
        if (isCancelled()) {
            throw new TurnInterruptedException("轮次已中断");
        }
    }
}
