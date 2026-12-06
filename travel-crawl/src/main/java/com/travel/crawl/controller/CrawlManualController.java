package com.travel.crawl.controller;

import com.travel.common.data.SourceConfidence;
import com.travel.common.result.R;
import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.model.AttractionRaw;
import com.travel.crawl.service.CrawlService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 人工补录接口（F110-B Phase 3）：以 MANUAL 置信度提交字段修正，
 * 经执行队列发布导入（upsert，MANUAL 优先级最高）。仅 local/test 且开关开启时注册。
 */
@RestController
@RequestMapping("/api/v1/crawl")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "travel.crawl.manual-endpoint-enabled", havingValue = "true")
public class CrawlManualController {

    private final CrawlService crawlService;
    /** CE-D2：内部令牌（crawl 自持键 travel.crawl.internal-token——crawl 零 common 依赖红线
     * 保持自实现；缺省空串=fail-closed 拒入，与 M21-2/3 未配置 fail-closed 同族语义） */
    private final CrawlProperties crawlProperties;

    public record ManualRequest(String poiId, String name, String city, String type,
                                String description, Double lat, Double lng, String address,
                                String openHours, Double ticketPrice, Integer freeEntry,
                                Double rating, String tags, String imageUrl) {
    }

    @PostMapping("/items/manual")
    public R<Object> manual(@RequestBody ManualRequest req,
            @org.springframework.web.bind.annotation.RequestHeader(value = "X-Internal-Token", required = false)
            String internalToken) {
        // CE-D2：内部令牌校验（MessageDigest.isEqual 常量时间比较，与 CE-D4 ①同族独立落地）
        String expected = crawlProperties.getInternalToken();
        if (expected == null || expected.isBlank()
                || !java.security.MessageDigest.isEqual(
                        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        (internalToken == null ? "" : internalToken)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            return R.fail(com.travel.common.exception.ErrorCode.ADMIN_FORBIDDEN.code(), "无权访问该端点");
        }
        if (req == null || !AttractionRaw.hasValidName(req.name())
                || !AttractionRaw.hasValidCity(req.city())) {
            return R.fail(40001, "name 与 city 必填");
        }
        AttractionRaw raw = new AttractionRaw(
                req.poiId(), req.name().trim(), req.city().trim(), "",
                req.type() == null || req.type().isBlank() ? crawlProperties.getAmap().getFallbackType() : req.type(),
                req.description(), req.lat(), req.lng(), req.address(), req.openHours(),
                req.ticketPrice(), req.freeEntry(), req.rating(), null,
                req.tags() == null || req.tags().isBlank() ? "[\"景点\"]" : req.tags(),
                "", req.imageUrl(), "manual", SourceConfidence.MANUAL,
                java.util.List.<String>of(), LocalDateTime.now().toString());
        return R.ok(crawlService.importManual(raw));
    }
}
