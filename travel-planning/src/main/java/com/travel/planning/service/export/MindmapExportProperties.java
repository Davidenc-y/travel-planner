package com.travel.planning.service.export;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CR-B4：导图导出词表外移（E-184 卫生面）——MindmapGenerator 硬编码注意事项 4 条+默认
 * 标题外移为配置（默认值=现硬编码逐字等价，yml 显式落键；键缺失=码内默认同值）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.planning.export.mindmap")
public class MindmapExportProperties {

    /** 注意事项 4 条（默认=MindmapGenerator 现硬编码逐字） */
    private List<String> defaultNotes = List.of(
            "提前查看天气预报", "携带必备证件", "记录紧急联系人", "注意人身安全");

    /** 默认标题（默认=现硬编码"旅行规划"） */
    private String defaultTitle = "旅行规划";
}
