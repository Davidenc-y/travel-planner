package com.travel.planning.controller;

import com.travel.common.config.GrayFlags;
import com.travel.common.web.support.InternalTokenSupport;
import com.travel.common.result.R;
import com.agentic.framework.workflow.support.ContextEnrichmentPort;
import com.travel.planning.service.itinerary.ItineraryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * M26-F2：webflux(8083) 灰度传输的内部桥端点（X-Internal-Token fail-closed，
 * 与 chat-writeback 同凭证模式）。供 webflux 侧 WebClient 端口调用：
 *
 * <ul>
 *   <li>CF-D1（2026-10-27）：chat-brief 端点退役——B2.4 留观判据 [BriefBridge] 发射点全仓
 *       不存在（D 报告新证据=留观前提消失）+仓内零调用方，终局退役；brief 读取由
 *       RedisItineraryBriefPort（B2.1 快照 + B2.2 @Primary）单源承接。</li>
 *   <li>GET  /api/v1/itineraries/chat-session-itineraries?sessionId= —— 会话关联行程 id
 *       （suggestion 资格判定；<b>同时是 RedisItineraryBriefPort 的 id→session 映射来源，
 *       属 Redis 路径的活跃元数据通道，不随 brief 一起标注</b>）</li>
 *   <li>POST /api/v1/itineraries/chat-weather —— composed 上下文 → 天气参考段
 *       （enabled/配额/缓存逻辑全部留在 planning 单源；<b>天气尚无旁路，本端点仍是主路径，
 *       不标注；天气旁路化登记为候选批次</b>）</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/itineraries")
public class InternalChatSupportController {

    private final ItineraryService itineraryService;
    private final ContextEnrichmentPort chatWeatherContextPort;
    /** RK-16：内部令牌校验单点（原 requireInternalToken 私有方法收敛，语义逐字） */
    private final InternalTokenSupport internalTokenSupport;

    public InternalChatSupportController(ItineraryService itineraryService,
                                         ContextEnrichmentPort chatWeatherContextPort,
                                         InternalTokenSupport internalTokenSupport) {
        this.itineraryService = itineraryService;
        this.chatWeatherContextPort = chatWeatherContextPort;
        this.internalTokenSupport = internalTokenSupport;
    }

    /** 会话关联行程 id（suggestion 资格：无关联才询问）。 */
    @GetMapping("/chat-session-itineraries")
    public R<List<Long>> sessionItineraries(@RequestParam String sessionId,
                                            @RequestHeader(value = GrayFlags.HEADER_INTERNAL_TOKEN, required = false) String headerToken) {
        internalTokenSupport.requireValid(headerToken);
        return R.ok(itineraryService.findSessionItineraryIds(sessionId));
    }

    /** composed → 天气参考段（所有开关/配额/缓存逻辑留在 planning 单源实现内）。 */
    @PostMapping("/chat-weather")
    public R<String> weather(@RequestBody Map<String, String> body,
                             @RequestHeader(value = GrayFlags.HEADER_INTERNAL_TOKEN, required = false) String headerToken) {
        internalTokenSupport.requireValid(headerToken);
        return R.ok(chatWeatherContextPort.build(body.get("composed")));
    }
}
