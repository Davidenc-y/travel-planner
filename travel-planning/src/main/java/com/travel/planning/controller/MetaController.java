package com.travel.planning.controller;

import com.travel.common.config.ChatWordLists;
import com.travel.common.result.R;
import com.travel.planning.client.KnowledgeAdminClient;
import com.travel.planning.config.UiCopyProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CV-G4b：前端枚举后端下发单源（planning 面）——偏好选项（ChatWordLists 单源）与
 * 景点类型标签（knowledge yml type-labels 单源经 Feign Map 透明代理）；原前端码内
 * INTEREST/PARTY 选项与 ATTRACTION_TYPE_LABELS 全部 retired。
 */
@RestController
@RequestMapping("/api/v1/meta")
@RequiredArgsConstructor
public class MetaController {

    private final ChatWordLists wordLists;
    private final KnowledgeAdminClient knowledgeAdminClient;
    /** CY-E3 op b1：示例文案与占位符下发单源 */
    private final UiCopyProperties uiCopyProperties;

    /** 兴趣词 + party 规范值域（前端偏好表单选项；后端 @Size/@PartyCanonicalValue 权威）。 */
    @GetMapping("/preference-options")
    public R<Map<String, List<String>>> preferenceOptions() {
        Map<String, List<String>> payload = new LinkedHashMap<>();
        payload.put("interestWords", wordLists.getInterestWords());
        payload.put("partyOptions", new ArrayList<>(wordLists.getFact().getPartyCanonical().values()));
        return R.ok(payload);
    }

    /** 景点类型标签（knowledge 单源；CW 审计修复：统一解包 knowledge R 信封防双层嵌套）。 */
    @GetMapping("/attraction-types")
    public R<Object> attractionTypes() {
        return AttractionProxyController.unwrap(knowledgeAdminClient.attractionTypes());
    }

    /** CY-E3 op b1：首页示例问句与占位符下发（匿名可读；前端 useUiCopy() 消费面）。 */
    @GetMapping("/ui-copy")
    public R<Map<String, Object>> uiCopy() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("suggestedPrompts", uiCopyProperties.getSuggestedPrompts());
        payload.put("searchPlaceholder", uiCopyProperties.getSearchPlaceholder());
        payload.put("destinationPlaceholder", uiCopyProperties.getDestinationPlaceholder());
        return R.ok(payload);
    }
}
