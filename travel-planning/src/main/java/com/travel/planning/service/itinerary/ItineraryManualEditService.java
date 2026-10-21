package com.travel.planning.service.itinerary;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.entity.itinerary.Itinerary;
import com.travel.common.enums.ItineraryStatus;
import com.travel.common.exception.BusinessException;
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
import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.export.MindmapGenerator;
import com.travel.planning.service.itinerary.ItineraryPersistenceService;
import com.travel.planning.service.writeback.WritebackEventPublisher;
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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItineraryManualEditService {

    /** 结构守卫：timeSlot 严格 HH:mm-HH:mm（前端时间选择器产出形态） */
    private static final Pattern SLOT = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d-([01]\\d|2[0-3]):[0-5]\\d$");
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
            throw new BusinessException(40401, "行程不存在: " + itineraryId);
        }
        if (!userId.equals(existing.getUserId())) {
            throw new BusinessException(40302, "无权访问该行程");
        }
        List<EditableDay> days = validateAndNormalize(existing, request);

        String newContent = buildContentJson(days, request.content().budgetEstimate());
        Integer currentVersion = existing.getVersion() == null ? 0 : existing.getVersion();
        if (isNoOpChange(existing.getContent(), newContent)) {
            return new ItineraryContentEditResponse(false, currentVersion, null);
        }

        EditableBudget budget = request.content().budgetEstimate() == null
                ? new EditableBudget(null, null, null, null, null, null, null)
                : request.content().budgetEstimate();
        double total = sum(budget.ticketCost()) + sum(budget.mealCost()) + sum(budget.transportCost())
                + sum(budget.hotelCost()) + sum(budget.otherCost());

        String mindmapData = buildMindmap(existing, days, newContent);
        String newStartDate = days.get(0).date() != null ? days.get(0).date() : existing.getStartDate();
        int rows = persistenceService.updateCompleted(itineraryId,
                ItineraryStatus.GENERATED.name(), newContent, mindmapData,
                java.math.BigDecimal.valueOf(total), days.size(), existing.getBudget(), newStartDate);
        if (rows <= 0) {
            throw new BusinessException(50001, "行程保存失败: " + itineraryId);
        }
        // R6-1：详情缓存直失（页面生成行程 sessionId 空时的唯一失效面）
        if (detailCache != null) {
            detailCache.evict(itineraryId);
        }
        // R6-1：会话联动条件化——sessionId 非空才发布（消费端切片与失效与业务类型无关）
        if (existing.getSessionId() != null && !existing.getSessionId().isBlank()) {
            writebackEventPublisher.publishRefineWritten(existing.getSessionId(), itineraryId, newContent);
        }
        log.info("[ManualEdit] 行程手动编辑保存: itineraryId={}, version={} to {}, sessionId={}",
                itineraryId, currentVersion, currentVersion + 1, existing.getSessionId());
        return new ItineraryContentEditResponse(true, currentVersion + 1, null);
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
            return m;
        }
        if (node.isArray()) {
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

    /** 确定性思维导图重生成（ItineraryVersionPortImpl.buildMindmap 同形态：失败保留 null）。 */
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
            throw new BusinessException(40912, "行程当前状态不支持手动编辑: status=" + status);
        }
    }

    /** ② 结构守卫：days 1~30、每行 name 非空、timeSlot 格式（空天合法）。 */
    private void validateStructure(List<EditableDay> days) {
        if (days.isEmpty() || days.size() > MAX_DAYS) {
            throw new BusinessException(40001, "行程天数须在 1~" + MAX_DAYS + " 之间: " + days.size());
        }
        for (int i = 0; i < days.size(); i++) {
            EditableDay day = days.get(i);
            List<EditableAttraction> attractions = day.attractions() == null ? List.of() : day.attractions();
            for (EditableAttraction a : attractions) {
                if (a.name() == null || a.name().isBlank()) {
                    throw new BusinessException(40001, "第" + (i + 1) + "天存在未填名称的行程行");
                }
                if (a.timeSlot() != null && !a.timeSlot().isBlank() && !SLOT.matcher(a.timeSlot()).matches()) {
                    throw new BusinessException(40001,
                            "第" + (i + 1) + "天「" + a.name() + "」时间格式须为 HH:mm-HH:mm: " + a.timeSlot());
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
            throw new BusinessException(40909, "以下地点未在目的地「" + destination + "」解析到: "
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
            throw new BusinessException(40910, "同日行程时间重叠（确认保留请重试 confirmedOverlap=true）: "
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
                    throw new BusinessException(40911, "第" + (i + 1) + "天「" + a.name() + "」"
                            + a.timeSlot() + " 超出开放时间 " + row.getOpenHoursNorm() + "（raw: "
                            + row.getOpenHours() + "）");
                }
            }
        }
    }

    private static List<EditableAttraction> safeAttractions(EditableDay day) {
        return day.attractions() == null ? List.of() : day.attractions();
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
