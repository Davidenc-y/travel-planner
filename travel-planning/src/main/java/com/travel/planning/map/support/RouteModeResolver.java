package com.travel.planning.map.support;

import com.travel.common.dto.ItineraryResponseDTO.DayPlan;
import com.travel.planning.map.model.GeoPoint;
import com.travel.planning.map.model.MapRouteMode;
import org.springframework.stereotype.Component;

/**
 * 行程交通文本/距离 → 路线模式决策（M12-2，策略模式）。
 * M18-2：距离阈值经 AmapMapProperties 配置（原硬编码 5000 米）。
 */
@Component
public class RouteModeResolver {

    private final com.travel.planning.map.amap.AmapMapProperties mapProps;

    public RouteModeResolver(com.travel.planning.map.amap.AmapMapProperties mapProps) {
        this.mapProps = mapProps;
    }

    /** CV-G5 C1：触发词单源注入（travel.planning.map.route-mode-words；field 注入=零 ctor 涟漪 D2 判例） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.planning.map.support.MapRouteProperties routeProps;

    /** CV-G5 C1：包级供值缝（CL-C10 判例；直构测试供触发词面）。 */
    public void setRouteModeWords(com.travel.planning.map.support.MapRouteProperties props) {
        this.routeProps = props;
    }

    public MapRouteMode resolve(DayPlan day, GeoPoint a, GeoPoint b) {
        String text = day == null ? "" : (day.getTransportMode() == null ? "" : day.getTransportMode());
        // CV-G5 C1：触发词读配置单源（未装配 props=两分支跳过→haversine 距离面兜底）
        if (routeProps != null && containsAny(text, routeProps.words("driving").toArray(new String[0]))) {
            return MapRouteMode.DRIVING;
        }
        if (routeProps != null && containsAny(text, routeProps.words("walking").toArray(new String[0]))) {
            return MapRouteMode.WALKING;
        }
        // 公交/地铁等暂不单独接入方向 API：可视化统一走驾车路网，
        // 近距离（≤5km）仍按步行处理，避免“虚线示意”影响地图体验。
        return haversineMeters(a, b) > mapProps.getModeWalkMaxMeters()
                ? MapRouteMode.DRIVING : MapRouteMode.WALKING;
    }

    static boolean containsAny(String text, String... keys) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String key : keys) {
            if (text.contains(key)) {
                return true;
            }
        }
        return false;
    }

    public static double haversineMeters(GeoPoint a, GeoPoint b) {
        double r = 6_371_000;
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat()))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
