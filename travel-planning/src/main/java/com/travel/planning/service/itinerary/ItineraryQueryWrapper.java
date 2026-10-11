package com.travel.planning.service.itinerary;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.travel.common.entity.itinerary.Itinerary;

import java.time.LocalDateTime;
import java.util.Arrays;

/**
 * BH-9：行程查询条件构造器（参照 MyBatis-Plus Wrapper 条件构造器模式）。
 * <p>收敛散落三处的 QueryWrapper&lt;Itinerary&gt; 字段串拼装（TripFactsPortImpl.recentTrips /
 * ItineraryBriefPortImpl / ItineraryServiceImpl.findSessionItineraryIds）；列名集中单源，
 * 旧 new QueryWrapper 直构路径保留不删（BH-9 迁移表"旧构造路径保留"）。</p>
 *
 * @author david_ency
 * @version 1.0-SNAPSHOT
 * @since 2026-10-10
 */
public final class ItineraryQueryWrapper {

    private final QueryWrapper<Itinerary> delegate = new QueryWrapper<>();

    private ItineraryQueryWrapper() {
    }

    public static ItineraryQueryWrapper itinerary() {
        return new ItineraryQueryWrapper();
    }

    public ItineraryQueryWrapper userId(Long userId) {
        delegate.eq("user_id", userId);
        return this;
    }

    public ItineraryQueryWrapper sessionId(String sessionId) {
        delegate.eq("session_id", sessionId);
        return this;
    }

    public ItineraryQueryWrapper createdSince(LocalDateTime since) {
        delegate.ge("created_at", since);
        return this;
    }

    public ItineraryQueryWrapper select(String... columns) {
        delegate.select(columns);
        return this;
    }

    public ItineraryQueryWrapper selectId() {
        delegate.select("id");
        return this;
    }

    public ItineraryQueryWrapper orderByUpdatedAtDesc() {
        delegate.orderByDesc("updated_at");
        return this;
    }

    public ItineraryQueryWrapper limit(int rows) {
        delegate.last("LIMIT " + rows);
        return this;
    }

    public QueryWrapper<Itinerary> build() {
        return delegate;
    }

    /** 常用列组：行程事实面（recentTrips 口径单源）。 */
    public static java.util.List<String> TRIP_FACT_COLUMNS = Arrays.asList(
            "id", "destination", "days", "budget", "party", "created_at");
}
