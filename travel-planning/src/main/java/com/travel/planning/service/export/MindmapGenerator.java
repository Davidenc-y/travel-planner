package com.travel.planning.service.export;

import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.dto.ItineraryResponseDTO.*;
import com.travel.common.util.JsonUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 思维导图生成服务
 *
 * <p>将行程数据转换为思维导图 JSON 结构，供前端 markmap 渲染。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
public class MindmapGenerator {

    /** CR-B4：导图词表配置注入（注意事项 4 条+默认标题外移，默认值=原硬编码逐字等价） */
    private final MindmapExportProperties exportProperties;

    public MindmapGenerator(MindmapExportProperties exportProperties) {
        this.exportProperties = exportProperties;
    }

    /**
     * 从行程内容 JSON 生成思维导图
     *
     * @param title        行程标题
     * @param destination  目的地
     * @param days         天数
     * @param budget       预算
     * @param contentJson  行程内容 JSON（含 dayPlans）
     * @return MindmapData
     */
    public MindmapData generate(String title, String destination, Integer days,
                                 String budget, String contentJson) {
        log.info("生成思维导图: title={}, destination={}", com.travel.common.util.LogHash.of(title), destination);   // CX-B6（S-15）

        List<Section> sections = new ArrayList<>();

        // Section 1: 行程安排
        List<String> dayItems = new ArrayList<>();
        dayItems.add("目的地：" + destination);
        dayItems.add("天数：" + days + " 天");
        if (budget != null) {
            dayItems.add("预算：" + budget + " 元");
        }
        // 尝试从 contentJson 解析每日摘要
        // C4/F3（清偿 struct/13 §10.2 #2）：实际结构为 routePlan.days（顶层无 days），
        // 原实现读顶层键导致每日摘要永远缺失；此处双路径兼容（优先 routePlan.days）
        try {
            Map<String, Object> content = JsonUtils.fromJson(contentJson, Map.class);
            List<?> dayPlans = null;
            if (content != null && content.containsKey("routePlan")) {
                Object routePlan = content.get("routePlan");
                if (routePlan instanceof Map) {
                    Object daysField = ((Map<?, ?>) routePlan).get("days");
                    if (daysField instanceof List) {
                        dayPlans = (List<?>) daysField;
                    }
                }
            } else if (content != null && content.get("days") instanceof List) {
                dayPlans = (List<?>) content.get("days");
            }
            if (dayPlans != null) {
                for (int i = 0; i < dayPlans.size(); i++) {
                    Map<?, ?> day = (Map<?, ?>) dayPlans.get(i);
                    Object summaryObj = day.get("summary");
                    String summary = summaryObj != null ? String.valueOf(summaryObj) : "第" + (i + 1) + "天";
                    dayItems.add("第" + (i + 1) + "天：" + summary);
                }
            }
        } catch (Exception e) {
            dayItems.add("（行程详情解析失败）");
        }
        sections.add(Section.builder().title("行程安排").items(dayItems).build());

        // Section 2: 预算规划
        List<String> budgetItems = new ArrayList<>();
        try {
            Map<String, Object> content = JsonUtils.fromJson(contentJson, Map.class);
            if (content != null && content.containsKey("budgetEstimate")) {
                Map<String, Object> budgetData = (Map<String, Object>) content.get("budgetEstimate");
                budgetItems.add(com.travel.domain.agent.render.SectionLabels.get("ticket") + "：" + budgetData.getOrDefault("ticketCost", "未估算") + " 元");
                budgetItems.add(com.travel.domain.agent.render.SectionLabels.get("meal") + "：" + budgetData.getOrDefault("mealCost", "未估算") + " 元");
                budgetItems.add(com.travel.domain.agent.render.SectionLabels.get("transport") + "：" + budgetData.getOrDefault("transportCost", "未估算") + " 元");
                budgetItems.add(com.travel.domain.agent.render.SectionLabels.get("hotel") + "：" + budgetData.getOrDefault("hotelCost", "未估算") + " 元");
                budgetItems.add(com.travel.domain.agent.render.SectionLabels.get("total") + "：" + budgetData.getOrDefault("totalCost", "未估算") + " 元");
            } else {
                budgetItems.add("（预算数据未生成）");
            }
        } catch (Exception e) {
            budgetItems.add("（预算解析失败）");
        }
        sections.add(Section.builder().title("预算规划").items(budgetItems).build());

        // Section 3: 注意事项（CR-B4：词表外移 travel.planning.export.mindmap.default-notes，默认=原硬编码）
        sections.add(Section.builder()
                .title("注意事项")
                .items(exportProperties.getDefaultNotes())
                .build());

        return MindmapData.builder()
                .title(title != null ? title : exportProperties.getDefaultTitle())
                .destination(destination)
                .days(days != null ? days.toString() : "")
                .budget(budget != null ? budget.toString() : "")
                .sections(sections)
                .build();
    }
}
