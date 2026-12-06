package com.travel.planning.service.itinerary;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.entity.itinerary.Itinerary;
import com.travel.common.entity.itinerary.ItineraryVersion;
import com.travel.common.enums.ItineraryStatus;
import com.travel.common.enums.SessionStatus;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.core.content.PromptSanitizers; // BZ-1a: migrated from travel.common.util
import com.agentic.framework.core.content.PatternProvider; // BZ-1a: migrated, bean via GuardDomainConfig bridge
import com.travel.memory.sessionstore.SessionStorePort;
import com.travel.planning.dto.ItineraryContentEditRequest;
import com.travel.planning.dto.ItineraryContentEditResponse;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.planning.dto.ItineraryContentEditRequest.EditableAttraction;
import com.travel.planning.dto.ItineraryContentEditRequest.EditableBudget;
import com.travel.planning.dto.ItineraryContentEditRequest.EditableDay;
import com.travel.planning.dto.ItineraryContentEditRequest.EditableRoutePlan;
import com.travel.planning.repository.AttractionEditLookupMapper;
import com.travel.planning.repository.AttractionEditLookupMapper.Row;
import com.travel.planning.repository.ItineraryMapper;
import com.travel.planning.repository.ItineraryVersionMapper;
import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.export.MindmapGenerator;
import com.travel.planning.service.itinerary.ItineraryPersistenceService;
import com.travel.planning.event.WritebackEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * BX-2b/2c：行程手动编辑校验+保存（E-122 不变式：建版必经 updateCompleted）。
 *
 * <p>校验序（硬约束）：状态守卫（仅 GENERATED/CONFIRMED，40912）→ 结构（days 1~30、
 * name 非空、timeSlot HH:mm-HH:mm、缺失 date 前一天+1 补齐）→ 地点存在（JOIN 单查
 * 精确等值，未命中→40909 带 names）→ 同日重叠（confirmedOverlap=true 放行，否则
 * 40910 带冲突对）→ openHours 包含（R7-2：norm 优先单区间，raw 回退；"全天"/多段/
 * 不可解析/end<=start 一律无约束，仅解析出单区间且越界→40911）。</p>
 *
 * <p>BX-2b 落地校验链 {@link #validateAndNormalize}；BX-2c 落地 apply() 保存流
 * （no-op 规范化比较/updateCompleted 建版/直失缓存/条件发布）。</p>
 *
 * <p>BY-3a 加固九项（2026-10-22）：①状态保持（CONFIRMED 编辑不降级）②预算全 null 服务端
 * 兜底回读 ③date 严格格式+timeSlot start&lt;end 硬校验 ④主表 days/startDate 独立更新
 * （R1-4 改道）⑤canonical 空数组与 null 同化 ⑥versionDiff 快照回读 ⑦40913 并发守护
 * （期望版本条件更新）⑧ARCHIVED 会话发布门 ⑨suggest LIKE 转义+city 必填（落 Attractions
 * 侧）。【A10 披露（R6-1 记档不修）】40911 多段营业时间整段放行=跨午休漏检，产品语义先
 * 裁决。【perPerson 披露（R7-1 记档）】手动编辑 perPerson=total 为既定语义（用户定总额）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItineraryManualEditService {

    /** CX-F3b：可选注入内容守卫（同 ItineraryRenameService CW-S3 判例；null 安全跳过） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.core.content.GuardService guardService;



    /** 结构守卫：timeSlot 严格 HH:mm-HH:mm（前端时间选择器产出形态） */
    private static final Pattern SLOT = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d-([01]\\d|2[0-3]):[0-5]\\d$");
    /** BY-3a③（J-7）：date 严格 yyyy-MM-dd */
    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    /** openHours 单区间（norm=HH:mm-HH:mm；raw 兼容 H:mm） */
    private static final Pattern RANGE = Pattern.compile("^(\\d{1,2}):(\\d{2})-(\\d{1,2}):(\\d{2})$");
    private static final int MAX_DAYS = 30;

    private final ItineraryMapper itineraryMapper;
    private final AttractionEditLookupMapper editLookupMapper;
    private final ItineraryPersistenceService persistenceService;
    private final MindmapGenerator mindmapGenerator;
    private final WritebackEventPublisher writebackEventPublisher;
    private final ItineraryDetailCache detailCache;
    private final ObjectMapper objectMapper;
    /** BY-3a⑥（R1-6）：versionDiff 回读直用 BaseMapper（零新 XML） */
    private final ItineraryVersionMapper versionMapper;
    /** BY-3a⑧（R6-1/A8）：ARCHIVED 会话发布门（planning 既有 SessionStorePort 通道） */
    private final SessionStorePort sessionStorePort;
    /** BY-3d（E-116 新入口）：发布面出口消毒词表提供者（yml 单源+ROLE_TOKENS，恒非空） */
    private final PatternProvider injectionPatternProvider;

    /**
     * BX-2c：保存流（E-122 不变式——content 建版必经 updateCompleted）。
     * 归属校验→校验链→规范化 no-op 比较（key 次序+数字形态双无关）→重算 totalCost/
     * perPerson/days→mindmap 重生成→updateCompleted 建版（versionDiff 自动）→详情缓存
     * 直失（R6-1）→sessionId 非空才发布 writeback 事件（R6-1，页面生成行程跳过）。
     */
    public ItineraryContentEditResponse apply(Long itineraryId, Long userId,
            ItineraryContentEditRequest request) {
        Itinerary existing = itineraryMapper.selectById(itineraryId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "行程不存在: " + itineraryId);
        }
        if (!userId.equals(existing.getUserId())) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.SESSION_ACCESS_DENIED.code(), "无权访问该行程");
        }
        List<EditableDay> days = validateAndNormalize(existing, request);

        // BY-3a②（J-5 下半/A-3）：预算五数值全 null=前端未传初值（历史轮）→ 回读旧 content
        // budgetEstimate 合并（currency/notes 同），防一键清零；合并先行=no-op 比较含合并结果
        EditableBudget budget = mergedBudget(request.content() == null ? null
                : request.content().budgetEstimate(), existing.getContent());

        String newContent = buildContentJson(days, budget);
        // CX-F3b op5：自由文本面（days/budget 摘要注记）接 GuardService deny（判例 CW-S3；
        // 拼合后一次 check——命中 40305 与聊天面出码一致）
        if (guardService != null) {
            var guard = guardService.check(String.valueOf(existing.getUserId()), newContent);
            if (!guard.allowed()) {
                throw new BusinessException(ErrorCode.CONTENT_BLOCKED,
                        guard.reason() == null ? "内容包含不安全信息" : guard.reason());
            }
        }
        Integer currentVersion = existing.getVersion() == null ? 0 : existing.getVersion();
        if (isNoOpChange(existing.getContent(), newContent)) {
            return new ItineraryContentEditResponse(false, currentVersion, null);
        }

        double total = sum(budget.ticketCost()) + sum(budget.mealCost()) + sum(budget.transportCost())
                + sum(budget.hotelCost()) + sum(budget.otherCost());

        String mindmapData = buildMindmap(existing, days, newContent);
        String newStartDate = days.get(0).date() != null ? days.get(0).date() : existing.getStartDate();
        // BY-3a①（J-6）：状态保持 existing.getStatus()（CONFIRMED 编辑后不再降级 GENERATED）；
        // BY-3a⑦（R2-3/R4-2）：期望版本条件更新（apply 内读 existing.getVersion()=期望值），
        // 影响行=0=他人已先保存 → 40913
        int rows = persistenceService.updateCompleted(itineraryId,
                existing.getStatus(), newContent, mindmapData,
                java.math.BigDecimal.valueOf(total), days.size(), existing.getBudget(), newStartDate,
                currentVersion);
        if (rows <= 0) {
            throw new BusinessException(ErrorCode.ITINERARY_VERSION_CONFLICT, "行程已被并发修改，请刷新后重试");
        }
        // BY-3a④（R1-4 改道）：主表 days/start_date 独立更新（updateCompleted patch 体禁改——
        // M28-7 时序契约；budget 不动=用户约束语义；startDate 仅非空才写，防边缘置 null）。
        // 字符串列 UpdateWrapper（R1-4 字面形态）：Lambda 形态依赖 MP 实体列缓存，单测无 MyBatis
        // 引导即抛（MybatisPlusException），列名面以 init_mysql.sql 实锚为准
        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Itinerary> mainPatch =
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Itinerary>()
                        .eq("id", itineraryId)
                        .set("days", days.size());
        if (newStartDate != null) {
            mainPatch.set("start_date", newStartDate);
        }
        itineraryMapper.update(null, mainPatch);
        // R6-1：详情缓存直失（页面生成行程 sessionId 空时的唯一失效面）
        if (detailCache != null) {
            detailCache.evict(itineraryId);
        }
        // R6-1：会话联动条件化——sessionId 非空才发布（消费端切片与失效与业务类型无关）；
        // BY-3a⑧（R6-1/A8）：ARCHIVED 会话发布门——归档会话跳过发布（详情缓存直失不受影响）；
        // BY-3d（E-116 新入口）：发布面出口消毒（remove-only；自由文本 summary/notes 等经保存
        // → 事件载荷进会话知识切片面——与 ChatBudgetStep 组装出口同词表单源；DB 存原文）
        if (existing.getSessionId() != null && !existing.getSessionId().isBlank()) {
            if (isSessionArchived(existing.getSessionId())) {
                log.info("[ManualEdit] 会话已归档，跳过 writeback 发布: sessionId={}",
                        existing.getSessionId());
            } else {
                writebackEventPublisher.publishRefineWritten(existing.getSessionId(), itineraryId,
                        PromptSanitizers.sanitize(newContent,
                                injectionPatternProvider.injectionPatterns()));
            }
        }
        // BY-3a⑥（R1-6）：versionDiff 回读（快照表按 itineraryId+新版本号直查）
        String versionDiff = readVersionDiff(itineraryId, currentVersion + 1);
        log.info("[ManualEdit] 行程手动编辑保存: itineraryId={}, version={} to {}, sessionId={}",
                itineraryId, currentVersion, currentVersion + 1, existing.getSessionId());
        return new ItineraryContentEditResponse(true, currentVersion + 1, versionDiff);
    }

    /** 存储内容 JSON（LinkedHashMap 固定键序；no-op 比较面=days 全字段+budgetEstimate 全字段）。 */
    private String buildContentJson(List<EditableDay> days, EditableBudget budget) {
        List<Map<String, Object>> dayList = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            EditableDay day = days.get(i);
            List<Map<String, Object>> attractions = new ArrayList<>();
            for (EditableAttraction a : safeAttractions(day)) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("name", a.name() == null ? null : a.name().trim());
                am.put("timeSlot", a.timeSlot());
                am.put("cost", a.cost());
                am.put("notes", a.notes());
                attractions.add(am);
            }
            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("day", i + 1);
            dm.put("date", day.date());
            dm.put("summary", day.summary());
            dm.put("attractions", attractions);
            dm.put("transportMode", day.transportMode());
            dm.put("hotelSuggestion", day.hotelSuggestion());
            dayList.add(dm);
        }
        Map<String, Object> routePlan = new LinkedHashMap<>();
        routePlan.put("days", dayList);
        Map<String, Object> estimate = new LinkedHashMap<>();
        if (budget != null) {
            estimate.put("ticketCost", budget.ticketCost());
            estimate.put("mealCost", budget.mealCost());
            estimate.put("transportCost", budget.transportCost());
            estimate.put("hotelCost", budget.hotelCost());
            estimate.put("otherCost", budget.otherCost());
        }
        double total = sum(budget == null ? null : budget.ticketCost())
                + sum(budget == null ? null : budget.mealCost())
                + sum(budget == null ? null : budget.transportCost())
                + sum(budget == null ? null : budget.hotelCost())
                + sum(budget == null ? null : budget.otherCost());
        estimate.put("totalCost", total);
        estimate.put("perPersonCost", total);
        if (budget != null) {
            estimate.put("currency", budget.currency());
            estimate.put("notes", budget.notes());
        }
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("routePlan", routePlan);
        content.put("budgetEstimate", estimate);
        return com.travel.common.util.JsonUtils.toJson(content);
    }

    /** no-op 判定（key 次序+数字形态双无关）：树规范化比较，相等=零写零版。 */
    private boolean isNoOpChange(String existingContent, String newContent) {
        try {
            if (existingContent == null || existingContent.isBlank()) {
                return false;
            }
            return canonical(objectMapper.readTree(existingContent))
                    .equals(canonical(objectMapper.readTree(newContent)));
        } catch (Exception e) {
            log.warn("[ManualEdit] no-op 比较解析失败（按变更处理）: {}", e.getMessage());
            return false;
        }
    }

    /** 树规范化：map 转 TreeMap（次序无关），数字转 BigDecimal stripTrailingZeros（60 与 60.0 同值）。 */
    private static Object canonical(com.fasterxml.jackson.databind.JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            java.util.TreeMap<String, Object> m = new java.util.TreeMap<>();
            node.fields().forEachRemaining(e -> m.put(e.getKey(), canonical(e.getValue())));
            // BY-3a⑤（J-7 尾）：null 值条目剔除——与缺键同化（JsonUtils NON_NULL 落库丢 null 键，
            // 新序列化含 null 键；null≡缺键≡[] 同一等价类，否则幻影 no-op 差异）
            m.values().removeIf(java.util.Objects::isNull);
            return m;
        }
        if (node.isArray()) {
            if (node.isEmpty()) {
                return null; // BY-3a⑤（J-7 尾）：空数组与 null 同化（前端 [] vs 库 null=语义等价，防幻影版本）
            }
            List<Object> l = new ArrayList<>();
            node.forEach(n -> l.add(canonical(n)));
            return l;
        }
        if (node.isNumber()) {
            return node.decimalValue().stripTrailingZeros();
        }
        return node.isBoolean() ? node.booleanValue() : node.asText();
    }

    private static double sum(Double v) {
        return v == null ? 0.0 : v;
    }

    /** 确定性思维导图重生成（ArtifactSyncAdapter.buildMindmap 同形态：失败保留 null）。 */
    private String buildMindmap(Itinerary holder, List<EditableDay> days, String contentJson) {
        try {
            ItineraryResponseDTO.MindmapData mindmap = mindmapGenerator.generate(
                    holder.getTitle() == null || holder.getTitle().isBlank()
                            ? holder.getDestination() + days.size() + "日游"
                            : holder.getTitle(),
                    holder.getDestination(),
                    days.size(),
                    holder.getBudget() != null ? holder.getBudget().toPlainString() : null,
                    contentJson);
            return mindmap == null ? null : com.travel.common.util.JsonUtils.toJson(mindmap);
        } catch (Exception e) {
            log.warn("[ManualEdit] 思维导图生成失败（保留 null）: itineraryId={}, error={}",
                    holder.getId(), e.getMessage());
            return null;
        }
    }

    /**
     * 五段校验链 + 归一化（缺失 date 前一天+1 补齐）。
     *
     * @return 补齐 date 后的 days（BX-2c 保存流以此为写入源）
     */
    public List<EditableDay> validateAndNormalize(Itinerary existing, ItineraryContentEditRequest request) {
        validateStatus(existing);
        EditableRoutePlan routePlan = request.content() != null ? request.content().routePlan() : null;
        List<EditableDay> days = routePlan != null && routePlan.days() != null
                ? routePlan.days() : List.of();
        List<EditableDay> normalized = fillMissingDates(days, existing.getStartDate());
        validateStructure(normalized);
        Map<String, Row> resolved = resolveAttractions(existing.getDestination(), normalized);
        checkOverlaps(normalized, request.confirmedOverlap());
        checkOpenHours(normalized, resolved);
        return normalized;
    }

    /** ① 状态守卫（R2-4）：仅 GENERATED/CONFIRMED 可编辑（GENERATING 在途竞态源头阻断）。 */
    private void validateStatus(Itinerary existing) {
        String status = existing == null ? null : existing.getStatus();
        if (!ItineraryStatus.GENERATED.name().equals(status)
                && !ItineraryStatus.CONFIRMED.name().equals(status)) {
            throw new BusinessException(ErrorCode.ITINERARY_NOT_EDITABLE, "行程当前状态不支持手动编辑: status=" + status);
        }
    }

    /** ② 结构守卫：days 1~30、每行 name 非空、timeSlot 格式（空天合法）。 */
    private void validateStructure(List<EditableDay> days) {
        if (days.isEmpty() || days.size() > MAX_DAYS) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "行程天数须在 1~" + MAX_DAYS + " 之间: " + days.size());
        }
        for (int i = 0; i < days.size(); i++) {
            EditableDay day = days.get(i);
            // BY-3a③（J-7）：date 严格 yyyy-MM-dd 且可解析（E-125 双端一致——后端必拦）
            if (day.date() != null && !day.date().isBlank()) {
                String d = day.date().trim();
                if (!DATE.matcher(d).matches()) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "第" + (i + 1) + "天日期格式须为 yyyy-MM-dd: " + d);
                }
                try {
                    LocalDate.parse(d);
                } catch (DateTimeParseException e) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "第" + (i + 1) + "天日期无法解析: " + d);
                }
            }
            List<EditableAttraction> attractions = day.attractions() == null ? List.of() : day.attractions();
            for (EditableAttraction a : attractions) {
                if (a.name() == null || a.name().isBlank()) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "第" + (i + 1) + "天存在未填名称的行程行");
                }
                if (a.timeSlot() != null && !a.timeSlot().isBlank()) {
                    if (!SLOT.matcher(a.timeSlot()).matches()) {
                        throw new BusinessException(ErrorCode.BAD_REQUEST,
                                "第" + (i + 1) + "天「" + a.name() + "」时间格式须为 HH:mm-HH:mm: " + a.timeSlot());
                    }
                    // BY-3a③（J-7）：start<end 硬校验（格式已过，parseRange null⇔start>=end）
                    if (parseRange(a.timeSlot()) == null) {
                        throw new BusinessException(ErrorCode.BAD_REQUEST,
                                "第" + (i + 1) + "天「" + a.name() + "」时间起点须早于终点: " + a.timeSlot());
                    }
                }
            }
        }
    }

    /** 缺失 date 补齐：前一天+1（种子=首个显式 date，否则行程 startDate，再否则今天）。 */
    private List<EditableDay> fillMissingDates(List<EditableDay> days, String itineraryStart) {
        String seed = itineraryStart;
        for (EditableDay day : days) {
            if (day.date() != null && !day.date().isBlank()) {
                seed = day.date();
                break;
            }
        }
        LocalDate cursor = parseDate(seed);
        List<EditableDay> out = new ArrayList<>(days.size());
        for (EditableDay day : days) {
            String date = day.date();
            if (date == null || date.isBlank()) {
                date = cursor == null ? null : cursor.toString();
            }
            if (date != null) {
                cursor = parseDate(date);
                if (cursor != null) {
                    cursor = cursor.plusDays(1);
                }
            }
            out.add(new EditableDay(day.day(), date, day.summary(), day.attractions(),
                    day.transportMode(), day.hotelSuggestion()));
        }
        return out;
    }

    /** ③ 地点存在（JOIN 单查精确等值）：未命中集合非空→40909 带 names。 */
    private Map<String, Row> resolveAttractions(String destination, List<EditableDay> days) {
        Set<String> names = new LinkedHashSet<>();
        for (EditableDay day : days) {
            for (EditableAttraction a : safeAttractions(day)) {
                names.add(a.name().trim());
            }
        }
        if (names.isEmpty()) {
            return Map.of();
        }
        List<Row> rows = editLookupMapper.findByCityAndNames(destination, List.copyOf(names));
        Map<String, Row> byName = rows == null ? Map.of() : rows.stream()
                .collect(Collectors.toMap(r -> r.getName().trim(), Function.identity(), (a, b) -> a));
        List<String> unresolved = names.stream().filter(n -> !byName.containsKey(n)).toList();
        if (!unresolved.isEmpty()) {
            throw new BusinessException(ErrorCode.ITINERARY_ATTR_UNRESOLVED, "以下地点未在目的地「" + destination + "」解析到: "
                    + unresolved);
        }
        return byName;
    }

    /** ④ 同日重叠：区间相交检测；非空且未确认→40910 带冲突对。 */
    private void checkOverlaps(List<EditableDay> days, boolean confirmedOverlap) {
        List<String> conflicts = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            List<EditableAttraction> timed = safeAttractions(days.get(i)).stream()
                    .filter(a -> a.timeSlot() != null && !a.timeSlot().isBlank())
                    .toList();
            for (int x = 0; x < timed.size(); x++) {
                for (int y = x + 1; y < timed.size(); y++) {
                    if (intersects(timed.get(x).timeSlot(), timed.get(y).timeSlot())) {
                        conflicts.add("第" + (i + 1) + "天 " + timed.get(x).name() + "×" + timed.get(y).name());
                    }
                }
            }
        }
        if (!conflicts.isEmpty() && !confirmedOverlap) {
            throw new BusinessException(ErrorCode.ITINERARY_TIME_OVERLAP, "同日行程时间重叠（确认保留请重试 confirmedOverlap=true）: "
                    + String.join("; ", conflicts));
        }
    }

    /** ⑤ openHours 包含（R7-2）：norm 优先单区间、raw 回退；不可解析一律无约束。 */
    private void checkOpenHours(List<EditableDay> days, Map<String, Row> resolved) {
        for (int i = 0; i < days.size(); i++) {
            for (EditableAttraction a : safeAttractions(days.get(i))) {
                if (a.timeSlot() == null || a.timeSlot().isBlank()) {
                    continue;
                }
                Row row = resolved.get(a.name().trim());
                if (row == null) {
                    continue;
                }
                int[] open = parseRange(row.getOpenHoursNorm() != null && !row.getOpenHoursNorm().isBlank()
                        ? row.getOpenHoursNorm() : row.getOpenHours());
                if (open == null) {
                    continue; // "全天"/多段/注记/不可解析/end<=start=无约束（不报错）
                }
                int[] slot = parseRange(a.timeSlot());
                if (slot == null) {
                    continue;
                }
                if (slot[0] < open[0] || slot[1] > open[1]) {
                    throw new BusinessException(ErrorCode.ITINERARY_TIME_OUT_OF_HOURS, "第" + (i + 1) + "天「" + a.name() + "」"
                            + a.timeSlot() + " 超出开放时间 " + row.getOpenHoursNorm() + "（raw: "
                            + row.getOpenHours() + "）");
                }
            }
        }
    }

    private static List<EditableAttraction> safeAttractions(EditableDay day) {
        return day.attractions() == null ? List.of() : day.attractions();
    }

    /**
     * BY-3a②（J-5 下半/A-3 骨架）：请求预算五数值全 null（前端未带初值的历史轮）→
     * 回读旧 content budgetEstimate 填充（currency/notes 同），防一键清零；
     * 请求任一数值非 null=显式编辑 → 原样（部分更新语义不回读）。
     */
    private EditableBudget mergedBudget(EditableBudget requested, String existingContent) {
        EditableBudget safe = requested == null
                ? new EditableBudget(null, null, null, null, null, null, null) : requested;
        boolean allNumericNull = safe.ticketCost() == null && safe.mealCost() == null
                && safe.transportCost() == null && safe.hotelCost() == null && safe.otherCost() == null;
        if (!allNumericNull || existingContent == null || existingContent.isBlank()) {
            return safe;
        }
        try {
            var old = objectMapper.readTree(existingContent).get("budgetEstimate");
            if (old == null || !old.isObject()) {
                return safe;
            }
            return new EditableBudget(
                    safe.ticketCost() != null ? safe.ticketCost() : oldDouble(old, "ticketCost"),
                    safe.mealCost() != null ? safe.mealCost() : oldDouble(old, "mealCost"),
                    safe.transportCost() != null ? safe.transportCost() : oldDouble(old, "transportCost"),
                    safe.hotelCost() != null ? safe.hotelCost() : oldDouble(old, "hotelCost"),
                    safe.otherCost() != null ? safe.otherCost() : oldDouble(old, "otherCost"),
                    safe.currency() != null ? safe.currency() : oldText(old, "currency"),
                    safe.notes() != null ? safe.notes() : oldText(old, "notes"));
        } catch (Exception e) {
            log.warn("[ManualEdit] 旧预算回读失败（按请求值处理）: {}", e.getMessage());
            return safe;
        }
    }

    private static Double oldDouble(com.fasterxml.jackson.databind.JsonNode node, String field) {
        return node.has(field) && node.get(field).isNumber() ? node.get(field).asDouble() : null;
    }

    private static String oldText(com.fasterxml.jackson.databind.JsonNode node, String field) {
        return node.has(field) && !node.get(field).isNull() ? node.get(field).asText() : null;
    }

    /** BY-3a⑥（R1-6）：快照表按 itineraryId+新版本号直查 versionDiff（BaseMapper 直用，零新 XML）；失败降级 null。
     * 字符串列 QueryWrapper（ItineraryVersionServiceImpl.detail 同形态；Lambda 形态依赖 MP 列缓存，单测面不友好）。 */
    private String readVersionDiff(Long itineraryId, int newVersion) {
        try {
            ItineraryVersion snap = versionMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ItineraryVersion>()
                    .eq("itinerary_id", itineraryId)
                    .eq("version", newVersion)
                    .last("LIMIT 1"));
            return snap == null ? null : snap.getVersionDiff();
        } catch (Exception e) {
            log.warn("[ManualEdit] versionDiff 回读失败（响应降级 null）: {}", e.getMessage());
            return null;
        }
    }

    /** BY-3a⑧（R6-1/A8）：ARCHIVED 会话判定（查询失败按未归档放行=发布语义不变）。 */
    private boolean isSessionArchived(String sessionId) {
        try {
            ChatSession session = sessionStorePort.findBySessionId(sessionId);
            return session != null && SessionStatus.ARCHIVED.name().equals(session.getStatus());
        } catch (Exception e) {
            log.warn("[ManualEdit] 会话状态查询失败（按未归档放行）: sessionId={}, err={}",
                    sessionId, e.getMessage());
            return false;
        }
    }

    /** "s-e"→[startMin, endMin]；非单区间（含"全天"/多段注记）/end<=start 返回 null=无约束。 */
    private static int[] parseRange(String text) {
        if (text == null) {
            return null;
        }
        var m = RANGE.matcher(text.trim());
        if (!m.matches()) {
            return null;
        }
        int start = Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
        int end = Integer.parseInt(m.group(3)) * 60 + Integer.parseInt(m.group(4));
        return end <= start ? null : new int[]{start, end};
    }

    private static boolean intersects(String a, String b) {
        int[] x = parseRange(a);
        int[] y = parseRange(b);
        return x != null && y != null && x[0] < y[1] && y[0] < x[1];
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim().substring(0, 10));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
