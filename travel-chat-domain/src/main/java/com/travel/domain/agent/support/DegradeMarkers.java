package com.travel.domain.agent.support;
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
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.travel.domain.agent.support.UserFence;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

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

    private DegradeMarkers() {
    }
}
