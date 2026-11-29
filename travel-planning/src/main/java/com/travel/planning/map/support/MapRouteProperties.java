package com.travel.planning.map.support;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CV-G5 C1：地图路线模式触发词单源（travel.planning.map.route-mode-words；
 * 原 RouteModeResolver 码内 10 词 retired）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.planning.map")
public class MapRouteProperties {

    /** driving/walking 两组触发词；缺键/空=启动失败（fail-fast）。 */
    private Map<String, List<String>> routeModeWords = new LinkedHashMap<>();

    @PostConstruct
    void validate() {
        for (String k : List.of("driving", "walking")) {
            List<String> v = routeModeWords.get(k);
            if (v == null || v.isEmpty()) {
                throw new IllegalStateException(
                        "travel.planning.map.route-mode-words." + k + " 未配置或为空（CV-G5 C1：码内触发词 retired）");
            }
        }
    }

    /** 组词视图（缺键=空表）。 */
    public List<String> words(String key) {
        List<String> v = routeModeWords.get(key);
        return v == null ? List.of() : v;
    }
}
