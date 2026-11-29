package com.travel.knowledge.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * CV-B4：管理编辑面配置（键 travel.admin.*）。
 *
 * <p>E-168：image-host-whitelist 为 yml 列表键——@ConfigurationProperties 绑定
 * （禁 @Value 聚合）；E-189 绑定断言测试随拍（AdminPropertiesBindingTest）。</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "travel.admin")
public class AdminProperties {

    /** imageUrl 允许的主机白名单（http/https 且 host 命中；空列表=拒绝一切外链）。 */
    private List<String> imageHostWhitelist = new ArrayList<>();
}
