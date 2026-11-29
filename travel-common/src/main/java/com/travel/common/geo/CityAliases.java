package com.travel.common.geo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CV-H6⑤：城市别名 k=v 解析单点（原 ChatWordLists/QueryUnderstandingProperties
 * 13 行逐字同体解析收敛——两载体 raw 对格式="别名=规范城"）。
 *
 * <p>解析语义：无 '=' 项跳过（宽松非 fail）；首 '=' 分割（别名含 '=' 防御）；
 * trim 双侧。yml 载体统一（travel.geo.city-aliases 单键）=G6 payload/审计段数据迁移面登记。</p>
 */
public final class CityAliases {

    private CityAliases() {
    }

    /** k=v 对列表 → 别名映射（懒解析结果形态）。 */
    public static Map<String, String> parse(List<String> pairs) {
        Map<String, String> m = new LinkedHashMap<>();
        if (pairs == null) {
            return Collections.unmodifiableMap(m);
        }
        for (String pair : pairs) {
            int idx = pair.indexOf('=');
            if (idx > 0 && idx < pair.length() - 1) {
                m.put(pair.substring(0, idx).trim(), pair.substring(idx + 1).trim());
            }
        }
        return Collections.unmodifiableMap(m);
    }
}
