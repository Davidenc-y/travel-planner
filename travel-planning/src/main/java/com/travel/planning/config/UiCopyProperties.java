package com.travel.planning.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CY-E3 op b1：首页示例问句与占位符后端下发单源（planning 面；原写死在前端代码里含城市名）。
 * 三字段缺省=不含城市名的通用文案（前端回落面同值）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.ui.copy")
public class UiCopyProperties {

    /** 首页示例问句（chat 页示例卡）。 */
    private List<String> suggestedPrompts = List.of(
            "帮我规划一次三日游，预算 3000 元",
            "来一次四日亲子游，喜欢海边",
            "两日文化景点游",
            "一日美食游");

    /** 景点页搜索占位符。 */
    private String searchPlaceholder = "搜索景点";

    /** 偏好面板目的地占位符。 */
    private String destinationPlaceholder = "如：目的地名称";
}
