package com.travel.planning.controller;

import com.travel.planning.dto.ItineraryContentEditRequest;
import com.travel.planning.dto.ItineraryContentEditResponse;
import com.travel.common.dto.ItineraryGenerateRequestDTO;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.result.PageResult;
import com.travel.common.result.R;
import com.agentic.framework.stream.core.StreamPreflight;
import com.agentic.framework.stream.core.StreamRequest;
import com.travel.planning.map.model.ItineraryMapRouteResponse;
import com.travel.planning.map.service.ItineraryMapRouteService;
import com.travel.planning.service.itinerary.ItineraryStreamingPipeline;
import com.travel.planning.service.itinerary.ItineraryService;
import com.travel.planning.service.export.ItineraryVersionService;
import com.travel.planning.stream.ItineraryStreamProperties;
import com.agentic.framework.stream.service.SseStreamAdapter;
import com.travel.planning.util.auth.AuthUtils;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import com.agentic.framework.stream.transport.AcceptNegotiator;
import com.agentic.framework.stream.transport.JsonStreamRenderer;
import com.agentic.framework.stream.transport.StreamResponseRenderer;
import com.travel.planning.controller.StreamResponseSupport;

/**
 * 行程接口
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/itineraries")
@RequiredArgsConstructor
public class ItineraryController {

    private final ItineraryService itineraryService;
    private final ItineraryStreamingPipeline itineraryStreamingPipeline;
    private final SseStreamAdapter sseStreamAdapter;
    private final ItineraryStreamProperties itineraryStreamProps;
    private final ItineraryVersionService itineraryVersionService;
    private final com.travel.planning.service.share.ShareTokenService shareTokenService;
    private final ItineraryMapRouteService itineraryMapRouteService;
    private final com.travel.planning.service.export.ItineraryIcsService itineraryIcsService;
    private final com.travel.planning.service.itinerary.ItineraryRenameService itineraryRenameService;
    /** BX-2d：手动编辑保存（校验+建版+缓存直失+条件发布收敛在编辑服务） */
    private final com.travel.planning.service.itinerary.ItineraryManualEditService itineraryManualEditService;
    /** M28-13：偏好元数据（party/interests）显式持久化 */
    private final com.travel.planning.service.itinerary.ItineraryPreferenceConstraintsService itineraryPreferenceConstraintsService;
    /** HC-3：详情读缓存失效挂钩（可选注入；缺省/停用时为 null，直接跳过） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planning.service.ItineraryDetailCache itineraryDetailCache;

    /**
     * 生成行程
     */
    @PostMapping("/generate")
    public R<ItineraryResponseDTO> generate(@Valid @RequestBody ItineraryGenerateRequestDTO req) {
        log.info("生成行程: destination={}, days={}", req.getDestination(), req.getDays());
        // M16-1：身份仅认 accessToken（UserContextHolder）
        return R.ok(itineraryService.generate(req, AuthUtils.resolveUserId()));
    }

    /**
     * M6-15 Item 4：行程流式生成（SSE）。
     *
     * <p>注意：成功路径直接返回 SseEmitter（禁止 ResponseEntity 包装，见 M6-4）。</p>
     */
    @PostMapping("/generate/stream")
    public Object generateStream(@Valid @RequestBody ItineraryGenerateRequestDTO req,
                                 @RequestHeader(value = "Accept", required = false) String accept) {
        if (!itineraryStreamProps.isEnabled()) {
            return ResponseEntity.notFound().build();
        }
        // BJ-6（E-88）：单端点 Accept 协商——dual→SSE 优先=现网等价
        boolean jsonMode = AcceptNegotiator.negotiate(accept) == AcceptNegotiator.Mode.JSON;
        Long userId = AuthUtils.resolveUserId();
        StreamRequest request = new StreamRequest("itinerary", userId, null, null,
                req.getClientRequestId(), Map.of("req", req), null);
        StreamPreflight pre = itineraryStreamingPipeline.preflight(request);
        if (!pre.ok()) {
            return jsonMode ? StreamResponseSupport.jsonError(pre.code(), pre.message())
                    : sseError(pre.code(), pre.message());
        }
        if (jsonMode) {
            return StreamResponseSupport.jsonSuccess(new JsonStreamRenderer().render(
                    itineraryStreamingPipeline.stream(request, pre),
                    StreamResponseRenderer.RenderOptions.of(
                            itineraryStreamProps.getTimeoutMs(), itineraryStreamProps.getKeepaliveMs())));
        }
        SseEmitter emitter = sseStreamAdapter.toEmitter(
                itineraryStreamingPipeline.stream(request, pre),
                itineraryStreamProps.getTimeoutMs(),
                itineraryStreamProps.getKeepaliveMs());
        return emitter;
    }

    /** BC-1：SSE 错误帧——流式端点业务异常以 text/event-stream error 事件返回（P0-BC⑴ 格式冻结），
     * 替代 ResponseEntity<R> JSON body（Accept:text/event-stream 单值下内容协商 406 掩盖业务码的根因修复）。
     * 前端 sse.ts 消费 error 事件后挂 err.response.data 模拟既有 httpErrorCode 契约。 */
    private static ResponseEntity<String> sseError(int code, String message) {
        String body = "event: error\ndata: " + com.travel.common.util.JsonUtils.toJson(
                new java.util.LinkedHashMap<String, Object>() { { put("code", code); put("message", message == null ? "" : message); } }) + "\n\n";
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }

    /**
     * M4-9/P1-5：断点续跑（仅 FAILED / 僵尸 GENERATING 可续；归属校验在 Service）。
     * 同步等待（交互形态与 generate 一致，无轮询）。
     */
    @PostMapping("/{id}/resume")
    public R<ItineraryResponseDTO> resume(@PathVariable Long id) {
        log.info("行程续跑: id={}", id);
        return R.ok(itineraryService.resume(id, AuthUtils.resolveUserId()));
    }

    /**
     * 查询行程详情
     */
    @GetMapping("/{id}")
    public R<ItineraryResponseDTO> getById(@PathVariable Long id) {
        return R.ok(itineraryService.getById(id, AuthUtils.resolveUserId()));
    }

    /**
     * M27（E7）：导出行程 .ics（iCalendar）——确定性生成，零 LLM。
     * 认证 + 归属（40401/40306 与详情端点同语义）。
     */
    @GetMapping("/{id}/export.ics")
    public ResponseEntity<byte[]> exportIcs(@PathVariable Long id) {
        byte[] body = itineraryIcsService.exportIcs(AuthUtils.resolveUserId(), id);
        return ResponseEntity.ok()
                .header("Content-Type", "text/calendar;charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"itinerary-" + id + ".ics\"")
                .body(body);
    }

    /**
     * M12：行程地图路线（真实路网/住宿锚点；高德调用由配额+限频+缓存治理）。
     */
    @GetMapping("/{id}/map-routes")
    public R<ItineraryMapRouteResponse> mapRoutes(@PathVariable Long id) {
        return R.ok(itineraryMapRouteService.mapRoutes(id, AuthUtils.resolveUserId()));
    }

    /**
     * 分页查询用户行程
     */
    @GetMapping
    public R<PageResult<ItineraryResponseDTO>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return R.ok(itineraryService.listByUserId(AuthUtils.resolveUserId(), page, size));
    }

    /**
     * BX-2d：行程手动编辑保存（E-122 不变式：建版必经 updateCompleted，收敛在编辑服务）。
     * 归属校验对齐删除写法（resolveUserId 传服务，服务内 40401/40306）。
     */
    @org.springframework.web.bind.annotation.PutMapping("/{id}/content")
    public R<ItineraryContentEditResponse> editContent(@PathVariable Long id,
            @jakarta.validation.Valid @RequestBody ItineraryContentEditRequest request) {
        return R.ok(itineraryManualEditService.apply(id, AuthUtils.resolveUserId(), request));
    }

    /**
     * 删除行程
     */
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        itineraryService.delete(id, AuthUtils.resolveUserId());
        // BB-3：删除写点补 evict（缺口 #11，与 HC-3 既有写点失效链同口径；TTL 10min 兜底）
        if (itineraryDetailCache != null) {
            itineraryDetailCache.evict(id);
        }
        return R.ok();
    }

    /**
     * M28-6：行程标题重命名（详情页双击编辑；归属校验；同值幂等）。
     */
    @org.springframework.web.bind.annotation.PatchMapping("/{id}/title")
    public R<String> renameTitle(@PathVariable Long id,
                                 @RequestBody java.util.Map<String, String> body) {
        String result = itineraryRenameService.rename(AuthUtils.resolveUserId(), id, body.get("title"));
        // HC-3：标题写点主动失效详情缓存（TTL 10min 兜底）
        if (itineraryDetailCache != null) {
            itineraryDetailCache.evict(id);
        }
        return R.ok(result);
    }

    /**
     * M28-13：用户显式修改偏好元数据（同行人/兴趣）→ 行程约束列持久化。
     * body: { party?, interests? }——null/缺省字段不更新；同值幂等。
     */
    @PatchMapping("/{id}/constraints")
    public R<com.travel.common.dto.ItineraryResponseDTO> updateConstraints(
            @PathVariable Long id,
            @RequestBody java.util.Map<String, Object> body) {
        String party = body.get("party") == null ? null : String.valueOf(body.get("party"));
        @SuppressWarnings("unchecked")
        java.util.List<String> interests = body.get("interests") == null
                ? null : (java.util.List<String>) body.get("interests");
        ItineraryResponseDTO result = itineraryPreferenceConstraintsService.update(
                AuthUtils.resolveUserId(), id, party, interests);
        // HC-3：约束写点主动失效详情缓存（TTL 10min 兜底）
        if (itineraryDetailCache != null) {
            itineraryDetailCache.evict(id);
        }
        return R.ok(result);
    }

    /** M11-1：行程历史版本列表（本人行程，按版本倒序）。 */
    @GetMapping("/{id}/versions")
    public R<java.util.List<java.util.Map<String, Object>>> versions(@PathVariable Long id) {
        return R.ok(itineraryVersionService.list(id, AuthUtils.resolveUserId()));
    }

    /** M11-1：行程历史版本详情（只读快照回看）。 */
    @GetMapping("/{id}/versions/{version}")
    public R<java.util.Map<String, Object>> version(@PathVariable Long id,
                                                     @PathVariable Integer version) {
        return R.ok(itineraryVersionService.detail(id, version, AuthUtils.resolveUserId()));
    }

    /**
     * M13-2e/M15-4：版本切换（选中版本即当前使用，固定版本总数不递增）。
     * 保留 /rollback 兼容别名。
     */
    @PostMapping("/{id}/versions/{version}/switch")
    public R<java.util.Map<String, Object>> switchVersion(
            @PathVariable Long id,
            @PathVariable Integer version) {
        Integer activeVersion = itineraryVersionService.switchTo(
                AuthUtils.resolveUserId(), id, version);
        // HC-3：版本切换写点主动失效详情缓存（TTL 10min 兜底）
        if (itineraryDetailCache != null) {
            itineraryDetailCache.evict(id);
        }
        return R.ok(java.util.Map.of(
                "itineraryId", id, "version", activeVersion, "activeVersion", activeVersion));
    }

    @PostMapping("/{id}/versions/{version}/rollback")
    public R<java.util.Map<String, Object>> rollback(
            @PathVariable Long id,
            @PathVariable Integer version) {
        Integer activeVersion = itineraryVersionService.rollbackTo(
                AuthUtils.resolveUserId(), id, version);
        // HC-3：版本回退写点主动失效详情缓存（TTL 10min 兜底）
        if (itineraryDetailCache != null) {
            itineraryDetailCache.evict(id);
        }
        return R.ok(java.util.Map.of(
                "itineraryId", id, "version", activeVersion, "activeVersion", activeVersion));
    }

    /**
     * M25（E5）：生成行程分享链接（本人行程；token 无状态 HMAC 签名，默认 7 天有效 ≤30 clamp）。
     */
    @PostMapping("/{id}/share")
    public R<java.util.Map<String, Object>> share(@PathVariable Long id) {
        Long userId = AuthUtils.resolveUserId();
        String token = shareTokenService.issue(userId, id);
        return R.ok(java.util.Map.of("token", token));
    }
}
