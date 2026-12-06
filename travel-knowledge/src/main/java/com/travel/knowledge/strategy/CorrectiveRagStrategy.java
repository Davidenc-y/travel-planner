package com.travel.knowledge.strategy;

import com.travel.knowledge.rag.model.QueryIntent;
import com.travel.knowledge.rag.model.SearchResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * BU-9b-ii-b 形态裁定：本类=组合式装饰器（委托 hybrid 内核+纠错重建=业务判断
 * 语义），非内核策略——框架骨架面向内核策略（Naive/Hybrid 已迁移），装饰器留
 * 业务侧（辩证披露同 SelfRagStrategy）。
 */
/**
 * Corrective-RAG 策略（查询重写）
 *
 * <p>借鉴开源 Travel-Agent 的 Corrective-RAG 思想：</p>
 * <ol>
 *   <li>Step 1: 用原始 query 执行 HybridRAG 检索</li>
 *   <li>Step 2: 检查结果质量（数量 + 平均长度）</li>
 *   <li>Step 3: 质量差时，用 LLM 重写 query</li>
 *   <li>Step 4: 用重写后的 query 再次检索</li>
 *   <li>Step 5: 合并去重两次结果</li>
 * </ol>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Component("correctiveRag")
public class CorrectiveRagStrategy implements com.agentic.framework.rag.strategy.RagStrategyPort {

    /** 结果质量阈值：最少结果数 */
    private static final int MIN_RESULTS = 3;

    /**
     * 结果质量阈值：最小平均长度（F39 修正）。
     * 原 50 对景点 description（通常 10~40 字）过高，导致几乎每次查询都触发重写、
     * 且重写后结果与初始几乎相同；15 与短文本描述匹配，仅在真正质量差时重写。
     */
    private static final int MIN_AVG_LENGTH = 15;

    private final com.agentic.framework.rag.strategy.RagStrategyPort baseStrategy;
    private final ChatModel chatModel;

    @Autowired
    // M7 Batch 4：查询重写为高频短输出 → light 角色（质量由 RAG 评测门禁守护）
    public CorrectiveRagStrategy(@Qualifier("hybridRag") com.agentic.framework.rag.strategy.RagStrategyPort baseStrategy,
                                 @Qualifier("lightModel") ChatModel chatModel) {
        this.baseStrategy = baseStrategy;
        this.chatModel = chatModel;
    }

    /** CJ-E5 轮二：业务意图面（装饰器内部既有调用语义保留；@Override 移交 Port 面）。 */
    public List<SearchResult> retrieve(QueryIntent intent, int topK) {
        log.info("[CorrectiveRAG] query={}, intent={}", com.travel.common.util.LogHash.of(intent.rawQuery()), intent);   // CX-B6（S-15）

        // Step 1: 原始 query 检索
        List<SearchResult> initialResults = (List<SearchResult>) baseStrategy.retrieve(new com.agentic.framework.rag.model.RagQuery(intent.rawQuery(),
                java.util.Map.of()).withIntentPayload(intent), topK); // CV-I1⑤：attrs 旧键退役
        log.info("[CorrectiveRAG] 初始检索 {} 条", initialResults.size());

        // Step 2: 检查质量
        // MR-B2：lowConfidence 标记纳入降级判定输入——B1 阈值门控 gated 时结果集带标记，
        // 视为质量不达标走既有纠错路径（重写→重检索→合并）；门控关（默认）无标记零变更（E-33）。
        // S-A1：gate-threshold 经 A-0 标定为 0.19（原 0.5 全量误标），本判定触发频率随之回归真实低置信语义。
        if (checkQuality(initialResults) && !hasLowConfidence(initialResults)) {
            log.info("[CorrectiveRAG] 质量达标，直接返回");
            initialResults.forEach(r -> r.setSource("corrective_rag"));
            return initialResults;
        }
        if (hasLowConfidence(initialResults)) {
            log.info("[CorrectiveRAG] lowConfidence 触发纠错降级");
        }

        // Step 3: LLM 重写 query
        String reformulatedQuery = reformulateQuery(intent.rawQuery(), initialResults);
        log.info("[CorrectiveRAG] 重写 query: {} → {}", intent.rawQuery(), reformulatedQuery);
        // F40/P1：重写后保留原意图的 city/type 过滤，仅替换查询文本。
        QueryIntent correctedIntent = intent.withRawQuery(reformulatedQuery);

        // Step 4: 重写后检索
        List<SearchResult> correctedResults = (List<SearchResult>) baseStrategy.retrieve(new com.agentic.framework.rag.model.RagQuery(correctedIntent.rawQuery(),
                java.util.Map.of()).withIntentPayload(correctedIntent), topK); // CV-I1⑤：attrs 旧键退役
        log.info("[CorrectiveRAG] 重写后检索 {} 条", correctedResults.size());

        // Step 5: 合并去重
        List<SearchResult> merged = mergeResults(initialResults, correctedResults, topK);
        log.info("[CorrectiveRAG] 合并去重后 {} 条", merged.size());
        return merged;
    }

    /**
     * 检查结果质量
     */
    private boolean checkQuality(List<SearchResult> results) {
        if (results.size() < MIN_RESULTS) {
            return false;
        }
        double avgLength = results.stream()
                .mapToInt(r -> r.getSnippet() != null ? r.getSnippet().length() : 0)
                .average()
                .orElse(0);
        return avgLength >= MIN_AVG_LENGTH;
    }

    /**
     * MR-B2：低置信标记检测（B1 阈值门控 gated 时结果集带 lowConfidence=true；
     * 门控关（默认）恒 false——关闭态零变更，E-33）。
     */
    private boolean hasLowConfidence(List<SearchResult> results) {
        return results != null && results.stream()
                .anyMatch(r -> Boolean.TRUE.equals(r.getLowConfidence()));
    }

    /**
     * LLM 重写查询
     */
    private String reformulateQuery(String originalQuery, List<SearchResult> previousResults) {
        try {
            String context = previousResults.stream()
                    .limit(2)
                    .map(r -> r.getTitle() + ": " + (r.getSnippet() != null ? r.getSnippet().substring(0, Math.min(100, r.getSnippet().length())) : ""))
                    .reduce((a, b) -> a + "\n" + b)
                    .orElse("");

            String prompt = String.format("""
                    基于以下上下文，优化搜索查询以获得更好的旅游规划结果。

                    原始查询：%s
                    相关上下文：%s

                    请提供一个更精确的搜索查询（只返回查询语句，不要其他内容）：
                    """, originalQuery, context);

            String result = chatModel.call(prompt);
            return result != null ? result.trim() : originalQuery + " 旅游攻略 景点推荐";
        } catch (Exception e) {
            log.warn("[CorrectiveRAG] LLM 重写失败，使用兜底查询: {}", e.getMessage());
            return originalQuery + " 旅游攻略 景点推荐";
        }
    }

    /**
     * 合并去重两次检索结果
     */
    private List<SearchResult> mergeResults(List<SearchResult> results1, List<SearchResult> results2, int topK) {
        Set<String> seen = new HashSet<>();
        List<SearchResult> merged = new ArrayList<>();

        for (SearchResult r : results1) {
            String key = r.getDocId() != null ? r.getDocId() : r.getTitle();
            if (key != null && seen.add(key)) {
                merged.add(r);
            }
        }
        for (SearchResult r : results2) {
            String key = r.getDocId() != null ? r.getDocId() : r.getTitle();
            if (key != null && seen.add(key)) {
                merged.add(r);
            }
        }

        List<SearchResult> limited = merged.stream().limit(topK).toList();
        limited.forEach(r -> r.setSource("corrective_rag"));
        return limited;
    }

    @Override
    public String getType() {
        return "corrective_rag";
    }

    /** CJ-E5 轮二：Port 面（RagStrategyPort）——intentPayload 解包委托业务意图面
     *  （解包 cast 在业务侧=E5a 中立性裁定延续）。 */
    @Override
    public List<SearchResult> retrieve(com.agentic.framework.rag.model.RagQuery query, int topK) {
        Object payload = query.intentPayload();
        com.travel.knowledge.rag.model.QueryIntent intent = payload
                instanceof com.travel.knowledge.rag.model.QueryIntent qi
                ? qi
                : new com.travel.knowledge.rag.model.QueryIntent(null, null, java.util.List.of(),
                        false, query.rawQuery());
        return retrieve(intent, topK);
    }
}
