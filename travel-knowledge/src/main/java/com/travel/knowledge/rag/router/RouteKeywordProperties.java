package com.travel.knowledge.rag.router;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * CT-E1③：路由关键词绑定面（E-168 家族——新列表键 @ConfigurationProperties 绑定，
 * 禁 @Value 聚合列表；键族=travel.knowledge.rag-route.*〔与限流错误词同前缀〕；
 * 绑定生效断言=RouteKeywordPropertiesBindingTest 聚合计数）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.knowledge.rag-route")
public class RouteKeywordProperties {

    /** CT-E1③：权限组 4 词（原 classify 内联字面外移；yml 显式值=原值逐字） */
    private List<String> permissionKeywords = new ArrayList<>();
}
