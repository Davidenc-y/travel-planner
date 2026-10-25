package com.agentic.framework.gateway.guard;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.time.Duration;
import java.util.function.Predicate;

/**
 * CB-3a：限流韧性装饰器（业务壳直迁框架化）——包装任意 {@link ChatModel}，call/stream
 * 双通道对 errorClassifier 判定为可重试的异常按退避节拍重试 2 次（总尝试=3）；重试尽后
 * 原样上抛交宿主语义路由。装配先例=gateway 装饰器族（实现 ChatModel 三件套
 * call/stream/getDefaultOptions）。
 *
 * <p>E-135：错误分类谓词构造注入——框架零业务错误码词表（判定逻辑留宿主业务侧）；
 * 退避节拍毫秒值亦构造注入（宿主从配置解析）。语义边界：</p>
 * <ul>
 *   <li>call：非可重试异常零重试原样抛（重试只会重复必然失败或掩盖语义）；退避 sleep
 *       位于调用线程，阻塞退避与宿主轮次取消的中断语义兼容（sleep 中断→恢复中断位+
 *       IllegalStateException 上抛）；</li>
 *   <li>stream：订阅期抛错与流中 onError 统一经 defer+retryWhen 重投（<b>整流重启</b>——
 *       重启会重放该节点已产出的部分 token，属降级路径可接受语义，log.warn 留痕）；
 *       退避节拍两通道一致。</li>
 * </ul>
 * <p>中立性：纯 POJO 零 Spring 注解零业务词零业务键。</p>
 */
@Slf4j
public class RateLimitRetryChatModel implements ChatModel {

    /** 退避重试次数（2 次；总尝试=3；与直迁前业务壳同值）。 */
    static final int MAX_RETRIES = 2;

    private final ChatModel delegate;
    private final Predicate<Throwable> errorClassifier;
    private final long firstBackoffMillis;
    private final long secondBackoffMillis;

    /** 全参构造：分类谓词+退避节拍均由宿主注入（E-135）。 */
    public RateLimitRetryChatModel(ChatModel delegate, Predicate<Throwable> errorClassifier,
                                   long firstBackoffMillis, long secondBackoffMillis) {
        this.delegate = delegate;
        this.errorClassifier = errorClassifier;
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
                if (!errorClassifier.test(e)) {
                    throw e;
                }
                last = e;
                if (attempt < MAX_RETRIES) {
                    long backoff = attempt == 0 ? firstBackoffMillis : secondBackoffMillis;
                    log.warn("[RateLimitRetry] 模型限流，退避 {}ms 后重试（第 {}/{} 次）",
                            backoff, attempt + 1, MAX_RETRIES);
                    sleep(backoff);
                }
            }
        }
        log.warn("[RateLimitRetry] 模型限流重试尽（{} 次），上抛交宿主语义路由", MAX_RETRIES);
        throw last;
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> delegate.stream(prompt))
                .retryWhen(Retry.from(signals -> signals.flatMap(sig -> {
                    Throwable failure = sig.failure();
                    if (!(failure instanceof RuntimeException)
                            || !errorClassifier.test(failure)) {
                        return Mono.error(failure);
                    }
                    long done = sig.totalRetries();
                    if (done >= MAX_RETRIES) {
                        log.warn("[RateLimitRetry] 模型流式限流重试尽（{} 次），上抛交宿主语义路由",
                                MAX_RETRIES);
                        return Mono.error(failure);
                    }
                    long backoff = done == 0 ? firstBackoffMillis : secondBackoffMillis;
                    log.warn("[RateLimitRetry] 模型流式限流，退避 {}ms 后整流重启（第 {}/{} 次）",
                            backoff, done + 1, MAX_RETRIES);
                    return Mono.delay(Duration.ofMillis(backoff));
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
            throw new IllegalStateException("限流退避被中断", ie);
        }
    }
}
