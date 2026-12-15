package com.travel.knowledge.controller;

import com.travel.common.exception.ErrorCode;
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

    /** CV-G4b：城市后缀单源注入（travel.rag.query-understanding.city-suffixes；field 注入=零 ctor 涟漪 D2 判例） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.knowledge.rag.config.QueryUnderstandingProperties queryUnderstandingProperties;
    /** BX-2a：联想端点直注 mapper（EtlController:34 同款先例；白名单未含 Service 层） */
    private final com.travel.knowledge.repository.AttractionMapper attractionMapper;

    /**
     * 分页查询景点
     */
    @GetMapping
    public R<PageResult<Attraction>> list(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer indexed,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        // CV-D5：size 钳 1..100（现无上限面收敛）
        int safeSize = Math.max(1, Math.min(size, 100));
        int safePage = Math.max(1, page);
        return R.ok(attractionService.list(city, type, safePage, safeSize, keyword, indexed));
    }

    /**
     * M5-1：全部城市列表（“浏览全部”下拉动态数据源）。
     * CV-G4b：响应附带城市后缀单源（travel.rag.query-understanding.city-suffixes；
     * 前端 DestinationAutocomplete CITY_SUFFIXES 码内字面 retired；field 注入=零 ctor 涟漪）。
     */
    @GetMapping("/cities")
    public R<com.travel.knowledge.dto.CityOptionsDTO> listCities() {
        // CX-E2b：城市后缀单源=CityNames（Nacos 残留键 query-understanding.city-suffixes 随 W0/DEPLOY 删除）
        java.util.List<String> suffixes = com.travel.common.util.CityNames.suffixes();
        return R.ok(new com.travel.knowledge.dto.CityOptionsDTO(attractionService.listCities(), suffixes));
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
     * CR-A4b（修订②）：景点名 lookup 只读轻通道（回答内景点链接 hover 懒取/focus 直达共用；
     * 禁走 RAG search——每 hover 太贵）。name 必填 trim 后 LIKE 前缀+全等优先排序；
     * limit 默认 3、帽 5（关键常量越界=P0-⑫ 面防呆）。转义与 limit 安全模式逐字复用
     * 既有 suggest 端点先例（BY-3a⑨ 同款）。修订⑥路由注：/lookup 字面量路径优先于
     * 既有 /{id} PathVariable（Spring 模式比较器保证），无冲突。
     */
    @GetMapping("/lookup")
    public R<List<com.travel.knowledge.dto.AttractionLookupDTO>> lookup(
            @RequestParam @jakarta.validation.constraints.NotBlank String name,
            @RequestParam(defaultValue = "3") int limit) {
        if (name == null || name.trim().isEmpty()) {
            // CW-B5：参数违规归位 PARAM_INVALID(40002)
            throw new com.travel.common.exception.BusinessException(ErrorCode.PARAM_INVALID, "name 不能为空");
        }
        int safeLimit = Math.max(1, Math.min(limit, 5));
        // BY-3a⑨（R6-1/A9）同款：LIKE 通配符转义（\ % _ 前置替换；MySQL LIKE 默认 ESCAPE '\'）
        String escaped = name.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return R.ok(attractionMapper.lookupByName(escaped, name.trim(), safeLimit));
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
        // CX-B3（F-10）：最小查询校验——过短或纯数字/符号/空白直接 400（gate-hard-per-item 不改，留审计 A/B）
        String q = req.query() == null ? "" : req.query().trim();
        if (q.length() < 2 || q.matches("[\\d\\s\\p{Punct}]+")) {
            throw new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.PARAM_INVALID, "检索词过短或无有效字符");
        }
        log.info("景点检索: query={}, ragType={}, topK={}", com.travel.common.util.LogHash.of(req.query()), req.ragType(), req.topK());   // CX-B6（S-15）
        // CY-F3 G-3：topK 上界 50（缺省/非正仍 10；防超大批量拉取）
        return R.ok(attractionService.search(req.query(), req.ragType(),
                Math.min(req.topK() <= 0 ? 10 : req.topK(), 50)));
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
        int topK = Math.min(req.topK() <= 0 ? 10 : req.topK(), 50); // CY-F3 G-3：上界 50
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
        // CV-F9：统一 JsonUtils 序列化（引号/换行安全面，替代手拼+引号替换）
        String body = "event: error\ndata: " + com.travel.common.util.JsonUtils.toJson(
                new java.util.LinkedHashMap<String, Object>() { { put("code", code); put("message", message == null ? "" : message); } }) + "\n\n";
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
