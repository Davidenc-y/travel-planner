package com.travel.domain.agent.support;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.SupervisorResponseSupport;

import java.util.List;

/**
 * EV-4/CL-B4：降级/诚实兜底文案唯一常量源（契约化——Python 评测侧
 * run_answer_eval.load_degrade_markers 按仓库根相对路径读本源正则提取，
 * 不再手抄双载体）。
 *
 * <p>E-169 grep-close：仓库 main 树降级文案字面量仅存本类一处；全部消费点
 * （NodeOutputDegradeFilter/DirectAnswerExecutor/SupervisorResponseSupport/
 * SupervisorResponseFormatter）改引常量。MARKERS ⊇ 原三占位符（不破坏历史
 * 报告重算）；「暂无推荐景点」「未找到该行程记录」为全清单扩充（诚实降级
 * 文案计入识别面=判分不污染均值，EV-4 语义）。</p>
 */
public final class DegradeMarkers {

    /** 降级占位全文案（NodeOutputDegradeFilter 段过滤消费） */
    public static final String DEGRADED_PLACEHOLDER = "(模型暂时不可用，本节内容已降级省略)";

    /** 直答兜底（answerDirect/answerDirectStream） */
    public static final String DIRECT_ANSWER_FALLBACK = "抱歉，暂时无法回答，请稍后重试。";

    /** 图流兜底（com.travel.domain.agent.render.SupervisorResponseSupport.buildFinalResponse） */
    public static final String PLANNING_FALLBACK = "抱歉，未能生成行程规划，请稍后重试。";

    /** 诚实降级空清单（SupervisorResponseFormatter） */
    public static final String NO_RECOMMENDATION = "暂无推荐景点";

    /** 回顾无切片（answerRecall 阻塞/流式两出口） */
    public static final String RECALL_NOT_FOUND = "未找到该行程记录，请确认您是否在本会话中生成过行程。";

    /** CM-B4：降级 JSON 段收口（com.travel.domain.agent.render.SupervisorResponseFormatter.format 统一判定出口——
     *  error-JSON 原样返回缺陷→本文案）。EV-4 铁律：MARKERS 内必须写<b>同一字面量</b>
     *  （Python 侧正则只认字符串字面量，写常量引用会被漏抽）；生产代码只引用常量。 */
    public static final String SECTION_UNAVAILABLE = "该部分内容暂时不可用，已跳过。";

    /** CM-D1：路由兜底终答文案（来源常量=ResponseTexts.GENERIC_ROUTE_FAILURE，
     *  service/support/；三消费点 ChatRoutingStep:176/:245+SupervisorRouteHandler:350）。
     *  EV-4 铁律：MARKERS 内=同一字面量逐字节（错误桶排除出 faith 均值=L2 杠杆；
     *  light 重定基=审计段一次性声明后冻结）。 */
    public static final String GENERIC_ROUTE_FAILURE = "抱歉，处理您的请求时出现错误，请稍后重试。";

    /** EV-4 契约面：降级答案识别子串（Python 侧提取消费；⊇ 原三占位符）。 */
    public static final List<String> MARKERS = List.of(
            "模型暂时不可用",
            "抱歉，暂时无法回答，请稍后重试",
            "抱歉，未能生成行程规划",
            "暂无推荐景点",
            "未找到该行程记录",
            "该部分内容暂时不可用，已跳过。",
            "抱歉，处理您的请求时出现错误，请稍后重试。");

    /** CX 实弹修正（2026-12-07）：模型调用失败降级的 trace 原因码（TraceAspect → DEGRADED:MODEL_UNAVAILABLE）。 */
    public static final String DEGRADED_REASON_MODEL = "MODEL_UNAVAILABLE";

    /**
     * CX 实弹修正（2026-12-07）：把本轮 trace 标成模型降级——段过滤替换发生处与全段降级出口共用。
     * 已标过的原因不覆盖；TraceContext 不在=空操作（单测直构/离线调用面零影响）。
     */
    public static void markModelDegraded() {
        if (com.agentic.framework.trace.core.TraceContext.active()
                && com.agentic.framework.trace.core.TraceContext.current().degradedReason == null) {
            com.agentic.framework.trace.core.TraceContext.current().degradedReason = DEGRADED_REASON_MODEL;
        }
    }

    /** CX 实弹修正（2026-12-07）：本轮模型失败特征码——段过滤在被吞的异常文本里识别后记录，后处理链全段降级时据此
     *  上抛对应的业务码。供应商欠费（400+Arrearage）→40303；预算窗用尽（LLMBudgetExceededException）→40309；
     *  供应商限流（429/Throttling）→40301。 */
    public static final String MODEL_FAILURE_ARREARAGE = "ARREARAGE";
    public static final String MODEL_FAILURE_BUDGET = "BUDGET_EXCEEDED";
    public static final String MODEL_FAILURE_RATE_LIMITED = "RATE_LIMITED";

    /** 本轮模型失败特征码：执行线程内"段过滤记录 → 后处理链消费"传递；带 requestId 防线程池串轮。 */
    private static final ThreadLocal<String[]> MODEL_FAILURE = new ThreadLocal<>();

    /** 优先级：欠费 > 预算用尽 > 限流（多段同时失败时保留最具体、最可行动的原因）；未知码最低。 */
    static int failureRank(String code) {
        if (MODEL_FAILURE_ARREARAGE.equals(code)) {
            return 3;
        }
        if (MODEL_FAILURE_BUDGET.equals(code)) {
            return 2;
        }
        return MODEL_FAILURE_RATE_LIMITED.equals(code) ? 1 : 0;
    }

    /** 记录本轮模型失败特征码（同线程；同一轮内高优先级不被低优先级覆盖）。 */
    public static void recordModelFailure(String code, String requestId) {
        String[] prev = MODEL_FAILURE.get();
        if (prev != null && requestId != null && requestId.equals(prev[1])
                && failureRank(prev[0]) > failureRank(code)) {
            return;
        }
        MODEL_FAILURE.set(new String[] {code, requestId});
    }

    /** 读取并清除本轮模型失败特征码；requestId 不匹配（线程池串轮/陈旧值）=null。 */
    public static String consumeModelFailure(String requestId) {
        String[] v = MODEL_FAILURE.get();
        MODEL_FAILURE.remove();
        return v != null && requestId != null && requestId.equals(v[1]) ? v[0] : null;
    }

    private DegradeMarkers() {
    }
}
