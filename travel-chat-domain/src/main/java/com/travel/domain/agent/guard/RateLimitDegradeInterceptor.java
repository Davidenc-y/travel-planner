package com.travel.domain.agent.guard;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.render.SectionLabels;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.travel.domain.agent.support.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import com.travel.domain.service.support.ModelQuotaExceptionSupport;
import lombok.extern.slf4j.Slf4j;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelCallHandler;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelInterceptor;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelRequest;
import com.alibaba.cloud.ai.graph.agent.interceptor.ModelResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BU-2b（R21 降级半·方案 C=ModelInterceptor 降级链）：限流节点级降级拦截器。
 * 注册为拦截器链<b>最外层</b>（AbstractReactSubAgent.degradeInterceptor，quota 之后
 * 追加=最后加入），仅捕获"重试尽后仍限流"（BU-2a {@link RateLimitRetryChatModel}
 * 退避 2 次后上抛的 429 状态级）并合成降级 ModelResponse——ReAct 循环视作正常模型
 * 应答→节点 outputKey 照常产出→<b>图继续、轮次完整完成</b>（闸门 A 验收语义：
 * mock 恒 429 完整完成而非 40303 中断）。额度类（403+quota→40303）与一切非限流
 * 异常<b>不捕获</b>原样上抛（额度绊线+三分路由语义零扰动）。
 *
 * <p>降级产物（确定性，结构冻结面）：budget=budgetEstimate JSON
 * {totalCost/perPersonCost/currency/ticketCost/mealCost/transportCost/hotelCost}，
 * 票价尽量取请求 messages 中 ticketPrice 数值求和（attractions JSON 契约字段，
 * BS-6 18 键族），取不到时用 {@link #TICKET_FALLBACK} 常量；餐饮/交通固定系数常量
 * （方案"常量入 PromptTemplates 或配置"——本轮以类常量落地，配置化留评估注记）。
 * preference=空结构 JSON（下游 supervisor 空偏好容忍，BK 系列先例）。
 * com.travel.domain.agent.render.SupervisorResponseFormatter.formatBudget 对非对象文本原样回显=结构安全网。</p>
 */
@Slf4j
public class RateLimitDegradeInterceptor extends ModelInterceptor {

    /** 降级估算常量（BU-2b 定版；配置化=评估注记留方案 §四 BU-2⑤ 同节）。 */
    public static final double TICKET_FALLBACK = 0d;
    public static final double MEAL_PER_DAY = 100d;
    public static final double TRANSPORT_PER_DAY = 50d;
    /** 缺省估算天数（请求面无可解析天数时）。 */
    public static final int DEFAULT_DAYS = 3;
    public static final String DEGRADED_NOTE = "（限流降级估算，非模型实估）";

    private static final Pattern TICKET_PRICE = Pattern.compile("\"ticketPrice\"\\s*:\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern DAYS = Pattern.compile("(\\d+)\\s*天");

    /** 降级形态：budgetEstimate 结构化 JSON / preference 空结构。 */
    public enum DegradeMode { BUDGET, PREFERENCE }

    private final DegradeMode mode;

    public RateLimitDegradeInterceptor(DegradeMode mode) {
        this.mode = mode;
    }

    @Override
    public String getName() {
        return "rateLimitDegradeInterceptor";
    }

    @Override
    public ModelResponse interceptModel(ModelRequest request, ModelCallHandler handler) {
        try {
            ModelResponse response = handler.call(request);
            if (response != null && response.getMessage() instanceof Flux<?> flux) {
                @SuppressWarnings("unchecked")
                Flux<ChatResponse> typed = (Flux<ChatResponse>) flux;
                return new ModelResponse(typed.onErrorResume(e -> {
                    if (e instanceof RuntimeException re && ModelQuotaExceptionSupport.isRateLimited(re)) {
                        log.warn("[RateLimitDegrade] {} 流式限流重试尽，节点级降级产出（图继续）", nodeLabel());
                        return Flux.just(degradedResponse(request));
                    }
                    return Flux.error(e);
                }));
            }
            return response;
        } catch (RuntimeException e) {
            if (ModelQuotaExceptionSupport.isRateLimited(e)) {
                log.warn("[RateLimitDegrade] {} 限流重试尽，节点级降级产出（图继续）", nodeLabel());
                return new ModelResponse(degradedResponse(request));
            }
            throw e;
        }
    }

    private String nodeLabel() {
        return mode == DegradeMode.BUDGET ? "budget_estimation" : "preference_analysis";
    }

    private ChatResponse degradedResponse(ModelRequest request) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(payload(request)))));
    }

    /** 降级文本：budget=结构化 JSON（票价尽量实取求和）；preference=空结构。 */
    public String payload(ModelRequest request) {
        if (mode == DegradeMode.PREFERENCE) {
            return "{\"degraded\":true,\"note\":\"" + DEGRADED_NOTE + "\"}";
        }
        double ticket = TICKET_FALLBACK;
        int days = DEFAULT_DAYS;
        String prompt = promptText(request);
        if (!prompt.isBlank()) {
            Matcher m = TICKET_PRICE.matcher(prompt);
            double sum = 0;
            boolean hit = false;
            while (m.find()) {
                sum += Double.parseDouble(m.group(1));
                hit = true;
            }
            if (hit) {
                ticket = sum;
            }
            Matcher d = DAYS.matcher(prompt);
            if (d.find()) {
                days = Math.max(1, Integer.parseInt(d.group(1)));
            }
        }
        double meal = MEAL_PER_DAY * days;
        double transport = TRANSPORT_PER_DAY * days;
        double total = ticket + meal + transport;
        return "{\"totalCost\":" + total + ",\"perPersonCost\":" + total
                + ",\"currency\":\"CNY\",\"ticketCost\":" + ticket
                + ",\"mealCost\":" + meal + ",\"transportCost\":" + transport
                + ",\"hotelCost\":0,\"degraded\":true,\"note\":\"" + DEGRADED_NOTE + "\"}";
    }

    /** 请求 messages 文本拼接（API 面缺失/空上下文安全=空串→常量系数路径）。 */
    private static String promptText(ModelRequest request) {
        if (request == null) {
            return "";
        }
        try {
            List<?> messages = request.getMessages();
            if (messages == null) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (Object m : messages) {
                if (m instanceof org.springframework.ai.chat.messages.Message msg
                        && msg.getText() != null) {
                    sb.append(msg.getText()).append('\n');
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            // API 面差异容错：降级路径本身禁再抛（否则降级变杀轮）
            return "";
        }
    }
}
