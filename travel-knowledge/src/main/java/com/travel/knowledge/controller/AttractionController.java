package com.travel.knowledge.controller;

import com.travel.common.entity.attraction.Attraction;
import com.travel.common.result.PageResult;
import com.travel.common.result.R;
import com.agentic.framework.stream.core.StreamPreflight;
import com.agentic.framework.stream.core.StreamRequest;
import com.travel.knowledge.service.RagStreamingPipeline;
import com.travel.knowledge.rag.model.SearchResult;
import com.travel.knowledge.service.AttractionService;
import com.travel.knowledge.stream.RagStreamProperties;
import com.agentic.framework.stream.service.StreamErrorMapper;
import com.agentic.framework.stream.service.SseStreamAdapter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * 景点接口
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/attractions")
@RequiredArgsConstructor
@org.springframework.validation.annotation.Validated
public class AttractionController {

    private final AttractionService attractionService;
    private final RagStreamingPipeline ragStreamingPipeline;
    private final SseStreamAdapter sseStreamAdapter;
    private final RagStreamProperties ragStreamProps;
    /** BX-2a：联想端点直注 mapper（EtlController:34 同款先例；白名单未含 Service 层） */
    private final com.travel.knowledge.repository.AttractionMapper attractionMapper;

    /**
     * 分页查询景点
     */
    @GetMapping
    public R<PageResult<Attraction>> list(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return R.ok(attractionService.list(city, type, page, size));
    }

    /**
     * M5-1：全部城市列表（“浏览全部”下拉动态数据源）
     */
    @GetMapping("/cities")
    public R<List<String>> listCities() {
        return R.ok(attractionService.listCities());
    }

    /**
     * BX-2a：景点名联想（手动编辑地点选择）。city/q 必填；limit 默认 8、超 20 截断。
     * 鉴权面=既有 /attractions 拦截器组（与 /search 同面，匿名问题属 BX+1 安全批）。
     */
    @GetMapping("/suggest")
    public R<List<com.travel.knowledge.dto.AttractionSuggestDTO>> suggest(
            @RequestParam @jakarta.validation.constraints.NotBlank String city,
            @RequestParam @jakarta.validation.constraints.NotBlank String q,
            @RequestParam(defaultValue = "8") int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 20));
        // BY-3a⑨（R6-1/A9）：LIKE 通配符转义（\ % _ 前置替换；MySQL LIKE 默认 ESCAPE '\'），
        // 防 "%"/"_" 通配全城匹配面
        String escaped = q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return R.ok(attractionMapper.suggestByCityAndName(city, escaped, safeLimit));
    }

    /**
     * 查询景点详情
     */
    @GetMapping("/{id}")
    public R<Attraction> getById(@PathVariable Long id) {
        return R.ok(attractionService.getById(id));
    }

    /**
     * RAG 景点检索
     */
    @PostMapping("/search")
    public R<List<SearchResult>> search(@RequestBody SearchRequest req) {
        log.info("景点检索: query={}, ragType={}, topK={}", req.query(), req.ragType(), req.topK());
        return R.ok(attractionService.search(req.query(), req.ragType(), req.topK()));
    }

    /**
     * M6-19：RAG 检索流式（SSE）。成功直接返回 SseEmitter。
     */
    @PostMapping("/search/stream")
    public Object searchStream(@RequestBody SearchRequest req,
                               @RequestHeader(value = "Accept", required = false) String accept) {
        if (!ragStreamProps.isEnabled()) {
            return ResponseEntity.notFound().build();
        }
        // BJ-7（E-88）：preflight 失败按 Accept 分支——SSE→error 帧对齐 chat 形态（消 406 残留隐患）；
        // JSON→既有 StreamErrorMapper+R.fail。成功路径不变。
        boolean jsonMode = com.agentic.framework.stream.transport.AcceptNegotiator.negotiate(accept)
                == com.agentic.framework.stream.transport.AcceptNegotiator.Mode.JSON;
        String ragType = req.ragType() == null || req.ragType().isBlank() ? "hybrid" : req.ragType();
        int topK = req.topK() <= 0 ? 10 : req.topK();
        StreamRequest request = new StreamRequest("rag", null, null, req.query(), null,
                Map.of("ragType", ragType, "topK", topK), null);
        StreamPreflight pre = ragStreamingPipeline.preflight(request);
        if (!pre.ok()) {
            return jsonMode
                    ? ResponseEntity.status(StreamErrorMapper.httpStatus(pre.code()))
                            .body(R.fail(pre.code(), pre.message()))
                    : sseError(pre.code(), pre.message());
        }
        SseEmitter emitter = sseStreamAdapter.toEmitter(
                ragStreamingPipeline.stream(request, pre),
                ragStreamProps.getTimeoutMs(),
                ragStreamProps.getKeepaliveMs());
        return emitter;
    }

    /** BC-1 对齐：SSE 错误帧（与 ChatController.sseError 格式冻结一致，P0-BC⑴）。 */
    private static ResponseEntity<String> sseError(int code, String message) {
        String body = "event: error\ndata: {\"code\":" + code + ",\"message\":\""
                + message.replace("\"", "'") + "\"}\n\n";
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }

    /**
     * 检索请求体
     */
    public record SearchRequest(String query, String ragType, int topK) {
        public SearchRequest {
            // F40/P1：ragType 缺省（null）走 auto 启发式路由。
            if (topK <= 0) topK = 10;
        }
    }
}
