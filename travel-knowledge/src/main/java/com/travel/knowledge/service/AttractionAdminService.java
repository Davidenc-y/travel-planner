package com.travel.knowledge.service;

import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.ErrorCode;
import com.travel.common.file.ImageValidator;
import com.travel.common.util.JsonUtils;
import com.travel.knowledge.config.AdminProperties;
import com.travel.knowledge.entity.AttractionMetric;
import com.travel.common.entity.attraction.Attraction;
import com.travel.knowledge.etl.AttractionFieldNormalizer;
import com.travel.knowledge.etl.EtlTaskService;
import com.travel.knowledge.rag.support.WebEnrichExtractor;
import com.travel.knowledge.repository.AttractionMapper;
import com.travel.knowledge.repository.AttractionMetricMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * CV-B4（B4a）：景点管理编辑服务——乐观并发（40908）+ 字段白名单校验（40010）+
 * 消毒/归一回写 + 写两表 + metric.indexed=0 + 任务进度链（taskId→writeEvent UPDATE）。
 *
 * <p>不可改字段：id/poiId/source/createdAt（patch 面不含即不可达）。校验不过抛
 * {@link ErrorCode#ADMIN_PATCH_INVALID}（message 带字段明细）；并发冲突抛
 * {@link ErrorCode#ADMIN_EDIT_CONFLICT}。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttractionAdminService {

    private static final Set<String> ALLOWED_TYPES =
            Set.of("CULTURE", "NATURE", "FOOD", "SHOPPING", "FAMILY", "LEISURE");

    private final AttractionMapper attractionMapper;
    private final AttractionMetricMapper metricMapper;
    private final EtlTaskService etlTaskService;
    private final com.travel.knowledge.etl.EtlOutboxService etlOutboxService;
    private final AdminProperties adminProperties;

    /** 编辑面（全部可空=部分更新；expectedUpdatedAt 非空时乐观并发校验）。 */
    @lombok.Builder
    public record AttractionPatch(String name, String city, String district, String type,
                                  String description, Double lat, Double lng, String address,
                                  List<String> tags, String imageUrl, BigDecimal rating,
                                  BigDecimal ticketPrice, Integer freeEntry, String openHours,
                                  String recommendedDuration, LocalDateTime expectedUpdatedAt) {
    }

    /** @return taskId（供进度轮询） */
    @Transactional
    public String update(Long id, AttractionPatch patch, Long operatorId) {
        Attraction row = attractionMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND, "景点不存在: " + id);
        }
        // 乐观并发：expectedUpdatedAt 非空且与行值不符 → 40908
        if (patch.expectedUpdatedAt() != null && row.getUpdatedAt() != null
                && !patch.expectedUpdatedAt().equals(row.getUpdatedAt())) {
            throw new BusinessException(ErrorCode.ADMIN_EDIT_CONFLICT.code(),
                    ErrorCode.ADMIN_EDIT_CONFLICT.message());
        }

        validate(patch);
        applyPatch(row, patch);
        row.setUpdatedAt(LocalDateTime.now());
        attractionMapper.updateById(row);

        // metric 面：indexed=0（重索引入队）+ openHours 族回写（norm 不可识别=NULL=DG-1b 语义）
        AttractionMetric metric = metricMapper.selectOne(new LambdaQueryWrapper<AttractionMetric>()
                .eq(AttractionMetric::getAttractionId, id));
        if (metric == null) {
            metric = new AttractionMetric();
            metric.setAttractionId(id);
        }
        metric.setIndexed(0);
        if (patch.openHours() != null) {
            metric.setOpenHours(patch.openHours());
            // CV-B4：normalizeOpenHours 不可识别=原样返回（非 null）——识别态判定后
            // 不可识别置 norm=NULL（方案 B4 语义与 DG-1b 对齐）
            String norm = AttractionFieldNormalizer.normalizeOpenHours(patch.openHours());
            metric.setOpenHoursNorm(recognized(norm) ? norm : null);
        }
        if (patch.rating() != null) {
            metric.setRating(patch.rating());
        }
        if (patch.ticketPrice() != null) {
            metric.setTicketPrice(patch.ticketPrice());
        }
        if (patch.freeEntry() != null) {
            metric.setFreeEntry(patch.freeEntry());
        }
        if (patch.recommendedDuration() != null) {
            metric.setRecommendedDuration(patch.recommendedDuration());
        }
        // AttractionMetric PK=attractionId（无自增 id）：按行存在性走 insert/updateById
        AttractionMetric existing = metricMapper.selectOne(new LambdaQueryWrapper<AttractionMetric>()
                .eq(AttractionMetric::getAttractionId, id));
        if (existing == null) {
            metricMapper.insert(metric);
        } else {
            metric.setAttractionId(id);
            metricMapper.updateById(metric);
            if (patch.openHours() != null && metric.getOpenHoursNorm() == null) {
                // CV 审计修复：updateById 默认跳过 null 字段——"不可识别置 NULL"须显式清空，
                // 否则旧的识别结果残留（可识别→不可识别的编辑不生效）。
                metricMapper.update(null, new LambdaUpdateWrapper<AttractionMetric>()
                        .eq(AttractionMetric::getAttractionId, id)
                        .set(AttractionMetric::getOpenHoursNorm, null));
            }
        }

        // 任务进度链（B3 设施）：taskId → outbox 行（同事务）
        String taskId = etlTaskService.create("SINGLE", 1, operatorId).getTaskId();
        etlOutboxService.writeEvent(id, "UPDATE", taskId);
        return taskId;
    }

    /** 不改数据：仅建任务+写 UPDATE 事件（触发重索引）。 */
    @Transactional
    public String reindex(Long id, Long operatorId) {
        Attraction row = attractionMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ErrorCode.SESSION_NOT_FOUND, "景点不存在: " + id);
        }
        String taskId = etlTaskService.create("SINGLE", 1, operatorId).getTaskId();
        etlOutboxService.writeEvent(id, "UPDATE", taskId);
        return taskId;
    }

    // ==================== 校验表（CV-B4 白名单 14 面） ====================

    private void validate(AttractionPatch p) {
        List<String> violations = new java.util.ArrayList<>();
        if (p.name() != null && (p.name().isBlank() || p.name().length() > 200)) {
            violations.add("name");
        }
        if (p.city() != null && (p.city().isBlank() || p.city().length() > 50)) {
            violations.add("city");
        }
        if (p.district() != null && p.district().length() > 50) {
            violations.add("district");
        }
        if (p.type() != null && !ALLOWED_TYPES.contains(p.type())) {
            violations.add("type");
        }
        if (p.description() != null && p.description().length() > 5000) {
            violations.add("description");
        }
        if ((p.lat() == null) != (p.lng() == null)) {
            violations.add("lat/lng");
        } else if (p.lat() != null
                && (p.lat() < -90 || p.lat() > 90 || p.lng() < -180 || p.lng() > 180)) {
            violations.add("lat/lng");
        }
        if (p.address() != null && p.address().length() > 500) {
            violations.add("address");
        }
        if (p.tags() != null) {
            if (p.tags().size() > 20 || p.tags().stream().anyMatch(t -> t == null || t.length() > 20)) {
                violations.add("tags");
            }
        }
        if (p.imageUrl() != null && !imageHostAllowed(p.imageUrl())) {
            violations.add("imageUrl");
        }
        if (p.rating() != null
                && (p.rating().signum() < 0 || p.rating().compareTo(BigDecimal.valueOf(5)) > 0
                || p.rating().scale() > 1)) {
            violations.add("rating");
        }
        if (p.ticketPrice() != null && p.ticketPrice().signum() < 0) {
            violations.add("ticketPrice");
        }
        if (p.freeEntry() != null && p.freeEntry() != 0 && p.freeEntry() != 1) {
            violations.add("freeEntry");
        }
        if (p.openHours() != null && p.openHours().length() > 100) {
            violations.add("openHours");
        }
        if (p.recommendedDuration() != null && p.recommendedDuration().length() > 50) {
            violations.add("recommendedDuration");
        }
        if (!violations.isEmpty()) {
            throw new BusinessException(ErrorCode.ADMIN_PATCH_INVALID.code(),
                    "修改内容不合法: " + String.join(",", violations));
        }
    }

    /** CV-B4：识别态判定——以规范化器的**输出形态**为准（整串=规范段/"全天"/"暂无"）。
     *  规范化器对不可识别输入"原样返回"（非 null）；原判定只查"串里含时间段"，会把
     *  "周二至周日 09:00-17:00,节假日以官方通知为准"这类带说明文字的原文误判为已识别，
     *  把原文整段写进 norm 列（CV 审计实弹抓出）。 */
    private static final java.util.regex.Pattern CANONICAL_OPEN_HOURS =
            java.util.regex.Pattern.compile("(?:\\d{2}:\\d{2}-\\d{2}:\\d{2})(?:;\\d{2}:\\d{2}-\\d{2}:\\d{2})*");

    private static boolean recognized(String norm) {
        return norm != null && (CANONICAL_OPEN_HOURS.matcher(norm).matches()
                || "全天".equals(norm) || "暂无".equals(norm));
    }

    /** imageUrl：仅 http/https 且主机 ∈ travel.admin.image-host-whitelist（空列表=拒绝一切外链）。 */
    private boolean imageHostAllowed(String imageUrl) {
        try {
            URI uri = URI.create(imageUrl);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            if (host == null) {
                return false;
            }
            List<String> whitelist = adminProperties.getImageHostWhitelist();
            return whitelist != null && whitelist.contains(host);
        } catch (Exception e) {
            return false;
        }
    }

    /** 部分更新：null=不改；文本字段过 checkExternalText 消毒（高危→40010）。 */
    private void applyPatch(Attraction row, AttractionPatch p) {
        if (p.description() != null) {
            String sanitized = WebEnrichExtractor.checkExternalText(p.description());
            if (sanitized == null) {
                throw new BusinessException(ErrorCode.ADMIN_PATCH_INVALID.code(),
                        "修改内容不合法: description 含高危内容");
            }
            row.setDescription(sanitized);
        }
        if (p.name() != null) row.setName(p.name());
        if (p.city() != null) row.setCity(p.city());
        if (p.district() != null) row.setDistrict(p.district());
        if (p.type() != null) row.setType(p.type());
        if (p.lat() != null) row.setLat(p.lat());
        if (p.lng() != null) row.setLng(p.lng());
        if (p.address() != null) row.setAddress(p.address());
        if (p.imageUrl() != null) row.setImageUrl(p.imageUrl());
        if (p.tags() != null) {
            // tags 列=JSON 数组文本（去重保序）
            List<String> distinct = List.copyOf(new LinkedHashSet<>(p.tags()));
            row.setTags(JsonUtils.toJson(distinct));
        }
    }
}
