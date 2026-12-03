package com.travel.common.util;

import com.travel.common.geo.GeoProperties;

import java.util.List;

/**
 * 城市名归一化（F108/F110-B 共享；CW-E2 后缀剥离单入口）——
 * 去"市/盟/县/区/旗/省/自治州/地区/自治县/矿区/林区/特别行政区"等后缀（GeoProperties.citySuffixes 长在前）。
 * 静态入口保留缺省表（与 GeoProperties 缺省同值）；Spring 面经 {@code setSuffixes} 注入覆写。
 */
public final class CityNames {

    private CityNames() {
    }

    /** CW-E2 + CW 审计修复：可注入后缀表（缺省与 GeoProperties 逐项同序——长在前）。 */
    private static volatile List<String> suffixes = List.of(
            "特别行政区", "自治州", "自治县", "地区", "矿区", "林区", "市", "盟", "县", "区", "旗", "省");

    /** Spring 装配面（GeoProperties 注入点；静态 volatile 覆写与既有调用零涟漪）。 */
    public static void setSuffixes(List<String> s) {
        if (s != null && !s.isEmpty()) {
            suffixes = List.copyOf(s);
        }
    }

    public static List<String> suffixes() {
        return suffixes;
    }

    /**
     * 后缀剥离单入口（首个命中后缀即剥离一次；无命中原样返回）。
     *
     * <p>CW 审计修复（保护库内权威短名）：
     * 1) 剥后剩余长度必须 &gt;= 2，防止 2 字地名（芒市/津市/辉县）被误剥为单字；
     * 2) 以"盟"结尾的地级行政区（兴安盟/锡林郭勒盟/阿拉善盟）在 CityCatalog 与库内均带"盟"作为规范短名，
     *    normalize 不剥离"盟"以免爬虫入库分裂城市名（suffixes() 仍保留"盟"供带清单核验的检索侧使用）。</p>
     */
    public static String normalize(String city) {
        String c = city == null ? "" : city.trim();
        for (String s : suffixes) {
            if ("盟".equals(s)) {
                continue;
            }
            if (c.endsWith(s) && c.length() - s.length() >= 2) {
                return c.substring(0, c.length() - s.length());
            }
        }
        return c;
    }
}

