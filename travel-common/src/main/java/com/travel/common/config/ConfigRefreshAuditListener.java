package com.travel.common.config;

import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * CY-D5 op6：配置热更审计——EnvironmentChangeEvent 键按最后一个点之前的前缀分组，
 * 一行 INFO（时间、变更键数、各前缀键数）；键名命中敏感族
 * （password|secret|token|pinyin-table|near-shape|intent-templates|vocab-families|pattern-rules）
 * 只计数、不输出键名。
 */
@org.springframework.stereotype.Component
public class ConfigRefreshAuditListener {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ConfigRefreshAuditListener.class);

    private static final Pattern SENSITIVE =
            Pattern.compile("password|secret|token|pinyin-table|near-shape|intent-templates|vocab-families|pattern-rules");

    @EventListener
    @Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
    public void onRefresh(EnvironmentChangeEvent event) {
        if (event == null || event.getKeys() == null || event.getKeys().isEmpty()) {
            return;
        }
        Map<String, Integer> byPrefix = new LinkedHashMap<>();
        int sensitive = 0;
        for (String key : event.getKeys()) {
            if (SENSITIVE.matcher(key).find()) {
                sensitive++;
                continue;
            }
            int dot = key.lastIndexOf('.');
            String prefix = dot > 0 ? key.substring(0, dot) : key;
            byPrefix.merge(prefix, 1, Integer::sum);
        }
        log.info("[ConfigRefreshAudit] 配置热更: 时间={}, 变更键数={}, 敏感键数={}, 前缀分布={}",
                java.time.LocalDateTime.now(), event.getKeys().size(), sensitive, byPrefix);
    }
}
