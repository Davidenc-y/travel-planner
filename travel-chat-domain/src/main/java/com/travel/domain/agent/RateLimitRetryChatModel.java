package com.travel.domain.agent;

import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/**
 * BU-2（R21 装饰器形态）：限流韧性装饰器——包装 lightModel，call/stream 双通道对
 * "限流类"异常（BU-1 {@link ModelQuotaExceptionSupport#isRateLimited}，HTTP 429
 * 状态级）退避重试 2 次（2s→5s）；重试尽后原样上抛（由 BU-1 三分路由转 40301，
 * 禁入额度绊线）。装配先例=gateway {@code RoleRoutingChatModel} 装饰器（实现
 * ChatModel 三件套 call/stream/getDefaultOptions）。
 *
 * <p>背景（BT 批四轮终局实弹）：BudgetAgent 恒 lightModel（turbo 档）供应商限流
 * 429 在 BU-1 前被误分类额度 40303→绊线杀 95% 完成轮；本装饰器为 light 图节点
 * 提供限流级韧性。语义边界：</p>
 * <ul>
 *   <li>额度类（403+quota→40303）/模型不可用（403 裸→40302）及其他一切非限流
 *       异常：<b>零重试</b>原样抛——重试只会重复必然失败（额度）或掩盖语义；</li>
 *   <li>stream 通道：订阅期抛错与流中 onError 统一经 defer+retryWhen 重投
 *       （<b>整流重启</b>——重启会重放该节点已产出的部分 token，属降级路径可接受
 *       语义，log.warn 留痕）；退避节拍两通道一致=精确 2s/5s；</li>
 *   <li>退避 sleep 位于调用线程（ReAct 循环 boundedElastic），阻塞退避与
 *       ChatService 轮次取消的中断语义兼容（sleep 中断→恢复中断位+上抛最后异常）。</li>
 * </ul>
 * <p>请求级 light 覆盖通道（BU-2⑤）：辩证不实施——light 角色定位=成本敏感固定档，
 * 请求级覆盖主链已够，评估注记见方案 §四 BU-2⑤。</p>
 */
@Slf4j
public class RateLimitRetryChatModel implements ChatModel {

    /** 退避重试次数（2 次；总尝试=3）。 */
    static final int MAX_RETRIES = 2;

    private final ChatModel delegate;
    private final long firstBackoffMillis;
    private final long secondBackoffMillis;

    /** 生产构造：退避 2s/5s（方案定版节拍）。 */
    public RateLimitRetryChatModel(ChatModel delegate) {
        this(delegate, 2_000L, 5_000L);
    }

    /** 可配置构造：生产由 AgentModelResolver 从配置解析节拍；测试也使用毫秒级值。 */
    public RateLimitRetryChatModel(ChatModel delegate, long firstBackoffMillis, long secondBackoffMillis) {
        this.delegate = delegate;
        this.firstBackoffMillis = firstBackoffMillis;
        this.secondBackoffMillis = secondBackoffMillis;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        RuntimeException last = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                return delegate.call(prompt);
            } catch (RuntimeException e) {
                if (!ModelQuotaExceptionSupport.isRateLimited(e)) {
                    throw e;
                }
                last = e;
                if (attempt < MAX_RETRIES) {
                    long backoff = attempt == 0 ? firstBackoffMillis : secondBackoffMillis;
                    log.warn("[RateLimitRetry] light 模型限流，退避 {}ms 后重试（第 {}/{} 次）",
                            backoff, attempt + 1, MAX_RETRIES);
                    sleep(backoff);
                }
            }
        }
        log.warn("[RateLimitRetry] light 模型限流重试尽（{} 次），上抛交由三分路由转 40301", MAX_RETRIES);
        throw last;
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> delegate.stream(prompt))
                .retryWhen(Retry.from(signals -> signals.flatMap(sig -> {
                    Throwable failure = sig.failure();
                    if (!(failure instanceof RuntimeException)
                            || !ModelQuotaExceptionSupport.isRateLimited(failure)) {
                        return Mono.error(failure);
                    }
                    long done = sig.totalRetries();
                    if (done >= MAX_RETRIES) {
                        log.warn("[RateLimitRetry] light 模型流式限流重试尽（{} 次），上抛交由三分路由转 40301",
                                MAX_RETRIES);
                        return Mono.error(failure);
                    }
                    long backoff = done == 0 ? firstBackoffMillis : secondBackoffMillis;
                    log.warn("[RateLimitRetry] light 模型流式限流，退避 {}ms 后整流重启（第 {}/{} 次）",
                            backoff, done + 1, MAX_RETRIES);
                    return Mono.delay(java.time.Duration.ofMillis(backoff));
                })));
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return delegate.getDefaultOptions();
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("限流退避被中断（轮次取消）", ie);
        }
    }
}
