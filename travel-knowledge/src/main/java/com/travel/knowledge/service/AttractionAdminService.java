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
import java.util.Map;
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

    /** CX-E2b：类型白名单单源退役硬编码 6 型 → TypeTaxonomy.loadDefault().codes()（新增型进 taxonomy 即放行，零代码）。 */
    private final Set<String> ALLOWED_TYPES =
            com.travel.common.geo.TypeTaxonomy.loadDefault().codes();

    private final AttractionMapper attractionMapper;
    private final AttractionMetricMapper metricMapper;
    private final EtlTaskService etlTaskService;
    private final com.travel.knowledge.etl.EtlOutboxService etlOutboxService;
    private final AdminProperties adminProperties;

    /** 编辑面（全部可空=部分更新；expectedUpdatedAt 非空时乐观并发校验；CW-D8：clearFields 显式清空）。 */
    @lombok.Builder
    public record AttractionPatch(String name, String city, String district, String type,
                                  String description, Double lat, Double lng, String address,
                                  List<String> tags, String imageUrl, BigDecimal rating,
                                  BigDecimal ticketPrice, Integer freeEntry, String openHours,
                                  String recommendedDuration, LocalDateTime expectedUpdatedAt,
                                  java.util.Set<String> clearFields) {

        /** CW-D8：clearFields 允许的显式清空白名单（主表文本/数值/经纬度 + 指标 openHoursNorm）。 */
        public static final java.util.Set<String> CLEARABLE_FIELDS = java.util.Set.of(
                "name", "city", "district", "type", "description", "address", "imageUrl",
                "recommendedDuration", "tags", "lat", "lng", "openHoursNorm");
    }

    /** @return taskId（供进度轮询） */
    @Transactional
    public String update(Long id, AttractionPatch patch, Long operatorId) {
        Attraction row = attractionMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ErrorCode.ATTRACTION_NOT_FOUND, "景点不存在: " + id);
        }
        // 乐观并发：expectedUpdatedAt 非空且与行值不符 → 40908
        if (patch.expectedUpdatedAt() != null && row.getUpdatedAt() != null
                && !patch.expectedUpdatedAt().equals(row.getUpdatedAt())) {
            throw new BusinessException(ErrorCode.ADMIN_EDIT_CONFLICT.code(),
                    ErrorCode.ADMIN_EDIT_CONFLICT.message());
        }

        // CW-D8：imageUrl 与现值相等时跳过白名单校验（现值保留=语义"不修改"而非"换值"）
        validate(patch, row);
        applyPatch(row, patch);
        row.setUpdatedAt(LocalDateTime.now());
        attractionMapper.updateById(row);
        // CW 审计修复：主表 clearFields 必须在 updateById(row) 之后执行（避免 row 内存旧值立即覆盖 NULL）
        applyMainClearFields(id, patch);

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
        // CW 审计修复：metric clearFields 在 metricMapper insert/updateById 之后显式置 NULL
        applyMetricClearFields(id, patch);

        // 任务进度链（B3 设施）：taskId → outbox 行（同事务）；CW-D2a：带目标
        String taskId = etlTaskService.create("SINGLE", 1, operatorId, "ATTRACTION", id).getTaskId();
        etlOutboxService.writeEvent(id, "UPDATE", taskId);
        return taskId;
    }

    /** 不改数据：仅建任务+写 UPDATE 事件（触发重索引）。 */
    @Transactional
    public String reindex(Long id, Long operatorId) {
        Attraction row = attractionMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(ErrorCode.ATTRACTION_NOT_FOUND, "景点不存在: " + id);
        }
        String taskId = etlTaskService.create("SINGLE", 1, operatorId, "ATTRACTION", id).getTaskId();
        etlOutboxService.writeEvent(id, "UPDATE", taskId);
        return taskId;
    }

    // ==================== 校验表（CV-B4 白名单 14 面） ====================

    private void validate(AttractionPatch p) {
        validate(p, null);
    }

    /** CW-D8：validate 带 row 面——imageUrl 与现值相等时跳过白名单校验。 */
    private void validate(AttractionPatch p, Attraction row) {
        List<String> violations = new java.util.ArrayList<>();
        // CW-D8：clearFields 冲突/成对/白名单校验（先于既有字段面）
        java.util.Set<String> clearing = p.clearFields() == null ? java.util.Set.of() : p.clearFields();
        if (!clearing.isEmpty()) {
            for (String f : clearing) {
                if (!AttractionPatch.CLEARABLE_FIELDS.contains(f)) {
                    violations.add("clearFields." + f);
                }
            }
            if (clearing.contains("lat") != clearing.contains("lng")) {
                violations.add("clearFields.lat/lng");
            }
            // 同字段在本次请求中既有入参值又在 clearFields=语义冲突（40010）
            for (String f : clearing) {
                Object incoming = switch (f) {
                    case "name" -> p.name();
                    case "city" -> p.city();
                    case "district" -> p.district();
                    case "type" -> p.type();
                    case "description" -> p.description();
                    case "address" -> p.address();
                    case "imageUrl" -> p.imageUrl();
                    case "recommendedDuration" -> p.recommendedDuration();
                    case "tags" -> p.tags();
                    case "lat" -> p.lat();
                    case "lng" -> p.lng();
                    default -> null;
                };
                if (incoming != null) {
                    violations.add("clearFields.conflict." + f);
                }
            }
        }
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
        if (p.imageUrl() != null && !p.imageUrl().equals(row == null ? null : row.getImageUrl())
                && !imageHostAllowed(p.imageUrl())) {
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
            // CW-D3：违规字段中文化（FIELD_LABELS 单源）
            throw new BusinessException(ErrorCode.ADMIN_PATCH_INVALID.code(),
                    "修改内容不合法: " + translateFields(violations));
        }
    }

    /** CW-D3：违规字段中文名单源（AttractionPatch 全字段）。 */
    private static final java.util.Map<String, String> FIELD_LABELS = java.util.Map.ofEntries(
            Map.entry("name", "名称"),
            Map.entry("city", "城市"),
            Map.entry("district", "区县"),
            Map.entry("type", "类型"),
            Map.entry("description", "描述"),
            Map.entry("imageUrl", "图片链接"),
            Map.entry("rating", "评分"),
            Map.entry("ticketPrice", "门票价格"),
            Map.entry("freeEntry", "免费标识"),
            Map.entry("openHours", "开放时间"),
            Map.entry("openHoursNorm", "开放时间"),
            Map.entry("recommendedDuration", "建议游玩时长"),
            Map.entry("lat", "纬度"),
            Map.entry("lng", "经度"),
            Map.entry("address", "地址"),
            Map.entry("phone", "联系电话"),
            Map.entry("source", "来源"),
            Map.entry("tags", "标签"));

    private static String translateFields(java.util.List<String> fields) {
        StringBuilder sb = new StringBuilder();
        for (String f : fields) {
            if (sb.length() > 0) {
                sb.append(",");
            }
            sb.append(FIELD_LABELS.getOrDefault(f, f));
        }
        return sb.toString();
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

    /**
     * CW-D8 + CW 审计修复：主表显式清空 clearFields。
     * 1) 仅在至少命中一个主表列时才执行 update（避免仅清 metric 列生成空 SET 非法 SQL）；
     * 2) 补齐 tags 置 NULL（与 CLEARABLE_FIELDS 白名单及 applyPatch 对齐）。
     */
    private void applyMainClearFields(Long id, AttractionPatch p) {
        java.util.Set<String> clearing = p.clearFields() == null ? java.util.Set.of() : p.clearFields();
        if (clearing.isEmpty()) {
            return;
        }
        LambdaUpdateWrapper<Attraction> uw = new LambdaUpdateWrapper<Attraction>()
                .eq(Attraction::getId, id);
        boolean hasMain = false;
        for (String f : clearing) {
            switch (f) {
                case "name" -> { uw.set(Attraction::getName, null); hasMain = true; }
                case "city" -> { uw.set(Attraction::getCity, null); hasMain = true; }
                case "district" -> { uw.set(Attraction::getDistrict, null); hasMain = true; }
                case "type" -> { uw.set(Attraction::getType, null); hasMain = true; }
                case "description" -> { uw.set(Attraction::getDescription, null); hasMain = true; }
                case "address" -> { uw.set(Attraction::getAddress, null); hasMain = true; }
                case "imageUrl" -> { uw.set(Attraction::getImageUrl, null); hasMain = true; }
                case "tags" -> { uw.set(Attraction::getTags, null); hasMain = true; }
                case "lat" -> { uw.set(Attraction::getLat, null); hasMain = true; }
                case "lng" -> { uw.set(Attraction::getLng, null); hasMain = true; }
                default -> {
                    // recommendedDuration / openHoursNorm 归 metric 表（见 applyMetricClearFields）
                }
            }
        }
        if (hasMain) {
            attractionMapper.update(null, uw);
        }
    }

    /** CW-D8 + CW 审计修复：metric 表显式清空（openHoursNorm / recommendedDuration）。 */
    private void applyMetricClearFields(Long id, AttractionPatch p) {
        java.util.Set<String> clearing = p.clearFields() == null ? java.util.Set.of() : p.clearFields();
        if (clearing.isEmpty()) {
            return;
        }
        if (clearing.contains("openHoursNorm") || clearing.contains("recommendedDuration")) {
            LambdaUpdateWrapper<com.travel.knowledge.entity.AttractionMetric> mw =
                    new LambdaUpdateWrapper<com.travel.knowledge.entity.AttractionMetric>()
                            .eq(com.travel.knowledge.entity.AttractionMetric::getAttractionId, id);
            if (clearing.contains("openHoursNorm")) {
                mw.set(com.travel.knowledge.entity.AttractionMetric::getOpenHoursNorm, null);
            }
            if (clearing.contains("recommendedDuration")) {
                mw.set(com.travel.knowledge.entity.AttractionMetric::getRecommendedDuration, null);
            }
            metricMapper.update(null, mw);
        }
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

    /** CX-F3b op6：字段消毒（null 直返；高危→40010 同 description 出码） */
    private String requireClean(String value, String field, Attraction row) {
        if (value == null) {
            return row == null ? null : currentValueFor(row, field);
        }
        String sanitized = WebEnrichExtractor.checkExternalText(value);
        if (sanitized == null) {
            throw new BusinessException(ErrorCode.ADMIN_PATCH_INVALID.code(),
                    "修改内容不合法: " + field + " 含高危内容");
        }
        return sanitized;
    }

    private String currentValueFor(Attraction row, String field) {
        return switch (field) {
            case "name" -> row.getName();
            case "city" -> row.getCity();
            case "district" -> row.getDistrict();
            case "type" -> row.getType();
            default -> null;
        };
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
        // CX-F3b op6：管理端自由文本四字段同 description 判例消毒（高危→40010；空值跳过）
        row.setName(requireClean(p.name(), "name", row));
        row.setCity(requireClean(p.city(), "city", row));
        row.setDistrict(requireClean(p.district(), "district", row));
        row.setType(requireClean(p.type(), "type", row));
        if (p.lat() != null) row.setLat(p.lat());
        if (p.lng() != null) row.setLng(p.lng());
        // CY-D4 op b1（L-6）：地址走 requireClean 同款消毒（null=不改守卫保留——
        // requireClean(null) 回退 currentValueFor，address/tags 不在其 switch=会误置空）
        if (p.address() != null) {
            row.setAddress(requireClean(p.address(), "address", row));
        }
        if (p.imageUrl() != null) row.setImageUrl(p.imageUrl());
        if (p.tags() != null) {
            // tags 列=JSON 数组文本（L-6：逐项 requireClean 消毒后再去重保序；高危→40010）
            List<String> cleaned = p.tags().stream()
                    .map(t -> requireClean(t, "tags", row))
                    .toList();
            row.setTags(JsonUtils.toJson(List.copyOf(new LinkedHashSet<>(cleaned))));
        }
    }
}
