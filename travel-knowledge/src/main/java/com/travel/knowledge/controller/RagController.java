package com.travel.knowledge.controller;

import com.travel.common.result.R;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.service.AttractionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * RAG 检索接口
 *
 * <p>供 travel-planning 模块通过 HTTP/Feign 调用的 RAG 检索端点。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/rag")
@RequiredArgsConstructor
public class RagController {

    private final AttractionService attractionService;

    /** CL-B1：检索出口消毒 Port（optional 注入=null=直构原行为；removal-only never-ADD）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.core.content.ContentSanitizerPort contentSanitizerPort;

    /** CL-B1：每卡自由文本字段过 sanitize（title/snippet=RagResult 父类字段；控制字符剥离+词面消毒）。 */
    private List<SearchResult> sanitizeCards(List<SearchResult> results) {
        if (contentSanitizerPort == null || results == null || results.isEmpty()) {
            return results;
        }
        for (SearchResult card : results) {
            if (card.getTitle() != null) {
                card.setTitle(contentSanitizerPort.sanitize(card.getTitle()));
            }
            if (card.getSnippet() != null) {
                card.setSnippet(contentSanitizerPort.sanitize(card.getSnippet()));
            }
        }
        return results;
    }

    /**
     * RAG 检索
     *
     * @param ragType 策略类型（naive/hybrid/self_rag/corrective_rag），缺省走 auto 路由
     * @param query   查询文本
     * @param topK    返回结果数（默认 10）
     * @return 检索结果列表
     */
    @GetMapping("/search")
    public R<List<SearchResult>> search(
            @RequestParam(required = false) String ragType,
            @RequestParam String query,
            @RequestParam(required = false, defaultValue = "10") int topK,
            @RequestParam(required = false) String ticketPriceMax,
            @RequestParam(required = false) String ratingMin,
            @RequestParam(required = false) String openHoursAfter,
            @RequestParam(required = false) String openHoursBefore,
            @RequestParam(required = false) String constraintTopN,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) Boolean freeOnly) { // CO-D1：传输落点（缺省 null=旧行为）
        // G-2：输入护栏——空/超长/控制字符统一友好拒绝（不暴露内部细节，与前端 input-guard 对齐）
        if (query == null || query.isBlank()) {
            return R.fail(40001, "查询内容为空");
        }
        String trimmed = query.trim();
        if (trimmed.length() > 500) {
            return R.fail(40001, "查询内容过长（≤500字），请精简后重试");
        }
        if (trimmed.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            return R.fail(40001, "查询内容包含非法控制字符");
        }
        // topK 范围护栏
        if (topK < 1 || topK > 50) {
            topK = Math.max(1, Math.min(topK, 50));
        }
        log.info("[RagController] ragType={}, query={}, topK={}", ragType, trimmed, topK);
        // H-1：缺省走 auto 自主路由（三层递进：supervisor→llm→heuristic），不再硬编码 hybrid
        String type = (ragType == null || ragType.isBlank()) ? "auto" : ragType;
        // CM-F2：参数前置构建+约束 dispatch 重载（旁路缓存+前置过滤）；post-retrieval 链保留=兜底
        var params = com.travel.knowledge.rag.support.ConstraintRequestParams.of(
                ticketPriceMax, ratingMin, openHoursAfter, openHoursBefore, constraintTopN, sortBy,
                freeOnly); // CO-D1：透传（删 of 内 null 硬编码）
        List<SearchResult> results = sanitizeCards(
                attractionService.search(trimmed, type, topK, params));
        java.util.function.Function<SearchResult, java.math.BigDecimal> priceOf =
                r -> r.getTicketPrice() == null ? null : java.math.BigDecimal.valueOf(r.getTicketPrice());
        java.util.function.Function<SearchResult, java.math.BigDecimal> ratingOf =
                r -> r.getRating() == null ? null : java.math.BigDecimal.valueOf(r.getRating());
        java.util.function.Function<SearchResult, Integer> freeOf = r -> null;
        java.util.function.Function<SearchResult, String> hoursOf = SearchResult::getOpenHours;
        // CM-F3：计数双载体同源（SearchResult 字段 + X-Constraint-Filtered 头=E2E 探针）
        int[] counts = new int[3];
        results = sanitizeCards(params.apply(results, priceOf, ratingOf, freeOf, hoursOf, counts));
        if (counts[0] != counts[1] || counts[2] > 0) {
            for (SearchResult r : results) {
                r.setConstraintFilteredBefore(counts[0]);
                r.setConstraintFilteredAfter(counts[1]);
                r.setConstraintFilteredUnknown(counts[2]);
            }
            try {
                var resp = org.springframework.web.context.request.RequestContextHolder
                        .getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes sra
                        ? sra.getResponse() : null;
                if (resp != null) {
                    resp.setHeader("X-Constraint-Filtered",
                            counts[0] + "/" + counts[1] + "/" + counts[2]);
                }
            } catch (Exception ignore) {
                // 无 servlet 面（单测/直构）=头承载跳过（字段面已承载）
            }
        }
        return R.ok(results);
    }
}
