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

    /** CV-G5 B1：error-keywords 列表绑定面（E-168：@Value 对 yml flow-list boot 面解析空=
     *  "改 yml 无效"缺陷；此处修复后 yml 现值 5 词原样生效；缺词表 fail-fast 在 provider 构造锚） */
    private List<String> errorKeywords = new ArrayList<>();
}
