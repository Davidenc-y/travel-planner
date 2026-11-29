package com.travel.planning.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/**
 * CV-D2：管理员角色判定属性（travel.admin.*；E-168 绑定形态）。
 *
 * <p>roleEnabled=false=回退键（仅白名单=旧行为；Nacos/环境代行回滚面）。
 * userIds=break-glass 白名单（F5 起 committed 缺省置空；逗号串/yml 数组双形态绑定）。
 * 与 F5 的 travel.admin.image-host-whitelist 同前缀不同键=互不冲突（各绑各字段）。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.admin")
public class AdminRoleProperties {

    /** 角色查库开关（true=role/status 查库判定；false=仅白名单=旧行为） */
    private boolean roleEnabled = true;

    /** break-glass 管理员白名单（优先于查库面） */
    private Set<Long> userIds = new HashSet<>();

    /** 角色判定缓存 TTL 秒（缺省 60） */
    private int cacheTtlSeconds = 60;
}
