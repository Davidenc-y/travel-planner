package com.travel.common.enums;

import java.util.Locale;

/** CY-A3：消费水平枚举单源（消费水平：与出行风格是两套枚举，COMFORT 在两边含义不同）。 */
public enum ConsumeLevel {
    ECONOMICAL, STANDARD, COMFORT, LUXURY;

    /** 宽松解析（去空白、转大写）；不是合法值返回 null。 */
    public static ConsumeLevel parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toUpperCase(Locale.ROOT);
        for (ConsumeLevel v : values()) {
            if (v.name().equals(s)) {
                return v;
            }
        }
        return null;
    }
}
