package com.travel.planning.service.export;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * CR-B4：导图导出词表外移（E-184 卫生面）——MindmapGenerator 硬编码注意事项 4 条+默认
 * 标题外移为配置（默认值=现硬编码逐字等价，yml 显式落键；键缺失=码内默认同值）。
 */
@Data
@Validated
@Component
@ConfigurationProperties(prefix = "travel.planning.export.mindmap")
public class MindmapExportProperties {

    /** 注意事项 4 条（CT-E1④：代码默认置空+@NotEmpty boot fail-fast——yml 显式值=原硬编码逐字） */
    @NotEmpty
    private List<String> defaultNotes;

    /** 默认标题（CT-E1④：置空+@NotBlank；yml 显式值=原值逐字） */
    @NotBlank
    private String defaultTitle;
}
