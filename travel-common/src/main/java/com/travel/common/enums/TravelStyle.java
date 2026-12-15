package com.travel.common.enums;

import java.util.Locale;

/** CY-A3：出行风格枚举单源（提示词、校验、预算系数共用同一词面）。 */
public enum TravelStyle {
    ECONOMY, COMFORT, LUXURY;

    /** 宽松解析（去空白、转大写）；不是合法值返回 null。 */
    public static TravelStyle parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toUpperCase(Locale.ROOT);
        for (TravelStyle v : values()) {
            if (v.name().equals(s)) {
                return v;
            }
        }
        return null;
    }
}
