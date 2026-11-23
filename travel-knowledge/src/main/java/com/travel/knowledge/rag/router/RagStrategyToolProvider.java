package com.travel.knowledge.rag.router;

import com.travel.knowledge.strategy.CorrectiveRagStrategy;
import com.travel.knowledge.strategy.HybridRagStrategy;
import com.travel.knowledge.strategy.NaiveRagStrategy;
import com.travel.knowledge.strategy.SelfRagStrategy;

import com.travel.common.util.JsonUtils;
import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.model.RagToolRequest;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.strategy.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * RAG 策略工具集（F42/P2）。
 *
 * <p>把四个检索策略封装为 {@link ToolCallback}，供 Agent 路由（Agentic RAG）调用；
 * 每个工具执行对应策略的 retrieve 并返回 JSON 数组结果。</p>
 */
@Slf4j
@Component
public class RagStrategyToolProvider {

    private final java.util.List<String> permissionKeywords;
    private final NaiveRagStrategy naiveStrategy;
    private final HybridRagStrategy hybridStrategy;
    private final SelfRagStrategy selfRagStrategy;
    private final CorrectiveRagStrategy correctiveRagStrategy;

    /** CR-B4：限流类错误词外移（travel.knowledge.rag-route.error-keywords，默认=原硬编码
     *  5 词逐字等价；yml 显式落键；权限类组保持 inline=安全分类面不外移，披露）。
     *  构造参数注入形（@Value 参数位；测试直构显式默认——反射注 @Value=P0 反模式禁）。 */
    private final List<String> rateLimitKeywords;

    public RagStrategyToolProvider(NaiveRagStrategy naiveStrategy,
                                   HybridRagStrategy hybridStrategy,
                                   SelfRagStrategy selfRagStrategy,
                                   CorrectiveRagStrategy correctiveRagStrategy,
                                   @org.springframework.beans.factory.annotation.Value(
                                           "${travel.knowledge.rag-route.error-keywords:限流,throttling,rate limit,429,额度}")
                                   List<String> rateLimitKeywords,
                                   com.travel.knowledge.rag.router.RouteKeywordProperties routeKeywords) {
        // CT-E1②③：词面镜像删除收口——CT-R31 修正：@Value 对 YAML flow-list 形态在 boot
        // 面解析空（E-168 家族同律=列表键禁 @Value；此处既有键兼容形态=默认 5 词兜底恢复，
        // fail-fast 转防御性保留〔显式空串态仍拒〕；permission 面走 @ConfigurationProperties Binder=无恙）
        if (rateLimitKeywords == null || rateLimitKeywords.stream().noneMatch(k -> k != null && !k.isBlank())) {
            throw new IllegalStateException(
                    "travel.knowledge.rag-route.error-keywords 未配置（CT-E1② fail-fast：缺词表禁静默）");
        }
        if (routeKeywords == null || routeKeywords.getPermissionKeywords() == null
                || routeKeywords.getPermissionKeywords().stream().noneMatch(k -> k != null && !k.isBlank())) {
            throw new IllegalStateException(
                    "travel.knowledge.rag-route.permission-keywords 未配置（CT-E1③ fail-fast：缺词表禁静默）");
        }
        this.permissionKeywords = routeKeywords.getPermissionKeywords();
        this.naiveStrategy = naiveStrategy;
        this.hybridStrategy = hybridStrategy;
        this.selfRagStrategy = selfRagStrategy;
        this.correctiveRagStrategy = correctiveRagStrategy;
        this.rateLimitKeywords = rateLimitKeywords;
    }

    /**
     * 四个策略工具（description 是 Agent 路由决策的关键依据）
     */
    public List<ToolCallback> toolCallbacks() {
        return List.of(
                tool("naive_search",
                        "关键词明确、短查询、只需快速文本检索时使用；仅 ES BM25，速度最快。",
                        naiveStrategy),
                tool("hybrid_search",
                        "通用推荐策略：BM25 文本 + 向量 KNN + RRF 融合，质量最高，没有特殊偏好时默认使用。",
                        hybridStrategy),
                tool("self_rag_search",
                        "需要先判断查询是否值得检索（闲聊/无效查询时跳过），再混合检索并按置信度过滤时使用。",
                        selfRagStrategy),
                tool("corrective_rag_search",
                        "初始检索质量差（结果少或摘要过短）时，用 LLM 重写查询并二次检索合并时使用。",
                        correctiveRagStrategy));
    }

    /**
     * 按工具名取单个策略工具（F43/P2.5：子 Agent 各绑定一个工具）
     */
    public ToolCallback toolByName(String name) {
        return toolCallbacks().stream()
                .filter(t -> name.equals(t.getToolDefinition().name()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未找到 RAG 策略工具: " + name));
    }

    private ToolCallback tool(String name, String description, com.agentic.framework.rag.strategy.RagStrategyPort strategy) {
        return FunctionToolCallback.builder(name, (RagToolRequest req, ToolContext ctx) -> execute(strategy, req))
                .description(description)
                .inputType(RagToolRequest.class)
                .build();
    }

    /**
     * 执行策略并返回 JSON 数组（供 Agent 原样回传）。
     * S-C3：异常不再裸抛（框架层无差别失败），改为结构化错误对象
     * {@code {code,type,hint}}——模型可区分限流（重试）与参数错（改参）。
     */
    private String execute(com.agentic.framework.rag.strategy.RagStrategyPort strategy, RagToolRequest req) {
        try {
            // F46：透传 keywords，保证 agent/supervisor 路径与启发式路径的意图快照一致。
            QueryIntent intent = new QueryIntent(req.city(), req.type(), req.keywords(), req.freeOnly(), req.query());
            // CJ-E5 轮二：Port 面 retrieve（intent 经 withIntentPayload 挂载）
            List<SearchResult> results = (List<SearchResult>) strategy.retrieve(
                    new com.agentic.framework.rag.model.RagQuery(intent.rawQuery(),
                            java.util.Map.of("intent", intent)).withIntentPayload(intent), req.topK());
            return JsonUtils.toJson(results);
        } catch (Exception e) {
            return JsonUtils.toJson(classify(e));
        }
    }

    /** S-C3：结构化工具错误（type∈retryable/param/permission/not_found；博客 1.5 四分类）。 */
    record ToolError(String code, String type, String hint) {
    }

    ToolError classify(Throwable e) { // CR-B4：static→实例（限流词表注入面读取；唯一调用点 :97 实例上下文）
        String message = e == null ? "" : String.valueOf(e.getMessage()).toLowerCase();
        if (e instanceof IllegalArgumentException
                || (e instanceof com.travel.common.exception.BusinessException be && be.getCode() / 1000 == 40 && be.getCode() % 1000 < 500 && be.getCode() < 40300)) {
            return new ToolError("TOOL_PARAM_INVALID", "param",
                    "参数不合法：请检查 query/topK/city/type 后修正重试");
        }
        if (rateLimitKeywords != null && rateLimitKeywords.stream().anyMatch(message::contains)) {
            return new ToolError("TOOL_RATE_LIMITED", "retryable",
                    "检索限流：请稍后重试或缩小检索范围");
        }
        if (permissionKeywords.stream().anyMatch(message::contains)) { // CT-E1③：词面外移绑定面
            return new ToolError("TOOL_PERMISSION_DENIED", "permission",
                    "无权执行该检索：请改用其他参数或换工具");
        }
        if (e instanceof com.travel.common.exception.BusinessException be && be.getCode() >= 40400 && be.getCode() < 40500) {
            return new ToolError("TOOL_NOT_FOUND", "not_found",
                    "目标资源不存在：请确认条件后重试或换工具");
        }
        return new ToolError("TOOL_TRANSIENT_ERROR", "retryable",
                "检索暂时不可用：请稍后重试；持续失败请改用其他工具");
    }
}
