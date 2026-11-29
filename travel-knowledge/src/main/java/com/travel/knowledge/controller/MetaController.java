package com.travel.knowledge.controller;

import com.travel.common.result.R;
import com.travel.knowledge.rag.config.QueryUnderstandingProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * CV-G4b：前端枚举后端下发单源（knowledge 侧）——景点类型标签
 * （原前端 constants ATTRACTION_TYPE_LABELS 码内字面 retired；经 planning
 * Map 透明代理面下发）。
 */
@RestController
@RequestMapping("/api/v1/meta")
@RequiredArgsConstructor
public class MetaController {

    private final QueryUnderstandingProperties queryUnderstandingProperties;

    @GetMapping("/attraction-types")
    public R<Map<String, String>> attractionTypes() {
        return R.ok(queryUnderstandingProperties.getTypeLabels());
    }
}
