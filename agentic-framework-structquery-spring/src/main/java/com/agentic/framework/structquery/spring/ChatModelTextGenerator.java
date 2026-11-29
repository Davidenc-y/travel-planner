package com.agentic.framework.structquery.spring;

import com.agentic.framework.structquery.nl.TextGenerator;
import org.springframework.ai.chat.model.ChatModel;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CV-C7（op1）：ChatModel 生成器适配（宿主面——注入 lightModel=RoleRoutingChatModel，
 * 自动继承预算闸/熔断）。超时路径 {@code future.cancel(true)}（skill 四硬规则①）；
 * 生成异常包装 IllegalStateException("nl_failed: …")——LlmSpecTranslator 捕获后落
 * REJECTED(nl_error:…) 诚实面。
 */
public final class ChatModelTextGenerator implements TextGenerator {

    private final ChatModel model;

    private final long timeoutMs;

    private final ExecutorService pool;

    public ChatModelTextGenerator(ChatModel model, long timeoutMs, ExecutorService pool) {
        this.model = model;
        this.timeoutMs = timeoutMs;
        this.pool = pool;
    }

    @Override
    public String generate(String prompt) {
        Future<String> f = pool.submit(() -> model.call(prompt));
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IllegalStateException("nl_timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            throw new IllegalStateException("nl_interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("nl_failed: " + e.getCause());
        }
    }
}
