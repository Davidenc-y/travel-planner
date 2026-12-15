package com.travel.knowledge.rag.router;

import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.fasterxml.jackson.core.type.TypeReference;
import com.travel.common.util.JsonUtils;
import com.agentic.framework.rag.support.misc.RagJsonExtractor;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.model.SearchResult;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.agentic.framework.core.exec.AgenticExecutors;
import com.agentic.framework.core.exec.LlmCallRunner;

/**
 * 自动路由 Agent（F42/P2，Agentic RAG 路由）。
 *
 * <p>针对复杂/多意图查询：ReactAgent 依据 QueryIntent 与四个策略工具的描述，
 * 选择并调用最合适的策略工具；工具返回 JSON 数组，Agent 被要求原样回传，
 * 本类解析回 {@link SearchResult} 列表。</p>
 *
 * <p>可靠性设计：初始化失败或调用超时（20s）/解析失败时返回 null，
 * 由 RagDispatcher 回退启发式路由，保证 auto 模式始终可用。</p>
 */
@Slf4j
@Component
public class AutoRagRouterAgent {

    /** S-A5/A-6（L1a）：墙钟 20s→6s——路由层预算低于 supervisor 执行层（8s），保证降级重试余量。
     *  CY-D4 op4（W-8）：常量退役→可配字段（E-168 带初始化值；缺省 6=旧行为逐字节等价） */
    @org.springframework.beans.factory.annotation.Value("${travel.rag.route.router-timeout-seconds:6}")
    private long routerTimeoutSeconds = 6;
    /** F46：与 RagSupervisorAgent 一致使用虚拟线程，避免公共 ForkJoinPool 争用 */
    private static final ExecutorService EXECUTOR = AgenticExecutors.createVirtual("knowledge-autoragrouter-router");

    private final ChatModel chatModel;
    private final RagStrategyToolProvider toolProvider;
    private ReactAgent agent;

    public AutoRagRouterAgent(ChatModel chatModel, RagStrategyToolProvider toolProvider) {
        this.chatModel = chatModel;
        this.toolProvider = toolProvider;
    }

    @PostConstruct
    public void init() {
        try {
            this.agent = ReactAgent.builder()
                    .name("rag_auto_router")
                    .description("复杂查询自动选择最合适的 RAG 检索策略")
                    .model(chatModel)
                    .systemPrompt(com.travel.common.util.PromptFiles.get("auto_rag_router_system"))
                    .instruction("""
                            根据给定的查询意图 JSON，选择并调用最合适的检索工具。

                            选择原则：
                            - 没有明确关键词/需要语义扩展 → hybrid_search
                            - 简单关键词短查询 → naive_search
                            - 需要先判断查询是否有效再检索 → self_rag_search
                            - 城市/类型明确的查询优先 hybrid_search（工具会自动按 city/type 过滤）

                            调用工具后，最终回答必须原样输出工具返回的 JSON 数组，不要添加任何前缀、后缀或解释。
                            """)
                    .tools(toolProvider.toolCallbacks())
                    .build();
            log.info("AutoRagRouterAgent 初始化完成，已注册 {} 个策略工具", toolProvider.toolCallbacks().size());
        } catch (Exception e) {
            log.error("AutoRagRouterAgent 初始化失败，auto 将回退启发式路由: {}", e.getMessage());
        }
    }

    /**
     * Agent 路由入口；失败/超时返回 null（由调用方回退）
     */
    public List<SearchResult> route(QueryIntent intent, int topK) {
        return route(intent, topK, null);
    }

    /**
     * CT-A2（#18）：带原始路由输出观测旁路的入口——rawSink 非空时回填原始 LLM 输出
     * （文本原样，截断由 RagDispatcher 落盘侧统一执行）；null=既有调用零变化。
     * 空/异常面 sentinel："empty"（未初始化/空输出）/"parse-error"（JSON 提取失败/异常面）。
     */
    public List<SearchResult> route(QueryIntent intent, int topK, java.util.function.Consumer<String> rawSink) {
        if (agent == null) {
            if (rawSink != null) {
                rawSink.accept("empty");
            }
            return null;
        }
        // S-B0/B-1（L1b，skill F23 清单）：与 RagSupervisorAgent 同构——future 提到 try 外持有引用，
        // get 超时后任务仍滞留虚拟线程，超时/异常路径统一 cancel(true) 消除 zombie 管线。
        // GraphRunnerException 为受检异常，lambda 内包装为 RuntimeException 再统一兜底。
        CompletableFuture<AssistantMessage> future = LlmCallRunner.supplyWithTimeout(
                "knowledge-autoragrouter-agent", EXECUTOR, routerTimeoutSeconds, TimeUnit.SECONDS, () -> {
            try {
                return agent.call(buildInput(intent, topK));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        try {
            AssistantMessage message = future.get(routerTimeoutSeconds, TimeUnit.SECONDS);
            String text = message == null ? null : message.getText();
            if (rawSink != null) {
                rawSink.accept(text == null || text.isBlank() ? "empty" : text);
            }
            String json = RagJsonExtractor.extract(text);
            if (json == null) {
                if (rawSink != null) {
                    rawSink.accept("parse-error");
                }
                log.warn("[AutoRagRouter] Agent 输出未包含有效 JSON，回退启发式");
                return null;
            }
            List<SearchResult> results = JsonUtils.fromJson(json, new TypeReference<List<SearchResult>>() {
            });
            if (results == null) {
                return null;
            }
            log.info("[AutoRagRouter] Agent 路由成功, 结果 {} 条", results.size());
            return results;
        } catch (Exception e) {
            if (rawSink != null) {
                rawSink.accept("parse-error");
            }
            future.cancel(true);
            log.warn("[AutoRagRouter] Agent 路由失败，回退启发式: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 把 QueryIntent 序列化为 Agent 输入（含 topK）
     */
    private String buildInput(QueryIntent intent, int topK) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", intent.rawQuery());
        m.put("city", intent.city());
        m.put("type", intent.type());
        m.put("keywords", intent.keywords());
        m.put("freeOnly", intent.freeOnly());
        m.put("topK", topK);
        return JsonUtils.toJson(m);
    }

}
