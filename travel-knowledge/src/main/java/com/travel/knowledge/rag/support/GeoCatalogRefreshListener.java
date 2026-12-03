package com.travel.knowledge.rag.support;

import com.travel.common.geo.GeoProperties;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * CW-E4 + CW 审计修复：travel.geo.* 键热更监听器——
 * 使用 LOWEST_PRECEDENCE 确保在 ConfigurationPropertiesRebinder 重绑 GeoProperties 后再同步
 * CityNames 静态后缀表（修复此前误将 citySuffixes 写入 blocklist 及竞态顺序缺陷）。
 */
@Component
public class GeoCatalogRefreshListener {

    private final GeoProperties geoProperties;

    public GeoCatalogRefreshListener(GeoProperties geoProperties) {
        this.geoProperties = geoProperties;
    }

    @Order(Ordered.LOWEST_PRECEDENCE)
    @EventListener
    public void onEnvironmentChange(EnvironmentChangeEvent event) {
        boolean touched = event.getKeys() == null || event.getKeys().isEmpty()
                || event.getKeys().stream().anyMatch(k -> k.startsWith("travel.geo."));
        if (!touched) {
            return;
        }
        com.travel.common.util.CityNames.setSuffixes(geoProperties.getCitySuffixes());
    }
}
