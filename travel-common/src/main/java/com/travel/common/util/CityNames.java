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

    /** CW-E2 + CW 审计修复：可注入后缀表（缺省与 GeoProperties 逐项同序——长在前；
     *  CY-E3 op5 尝试退役但 normalize() 无 Spring 路径也需后缀剥离→保留缺省表=安全回退）。
     *  缺省表单列为常量：CY-E3 起后缀单源在 committed yml（travel.geo.city-suffixes），
     *  本表是非 Spring 路径的回退——两者逐项相等由本地测试 GeoCitySuffixParityTest 钉住。 */
    static final List<String> DEFAULT_SUFFIXES = List.of(
            "特别行政区", "自治州", "自治县", "地区", "矿区", "林区", "市", "盟", "县", "区", "旗", "省");

    private static volatile List<String> suffixes = DEFAULT_SUFFIXES;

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
    /** CX-F7b：基础归一（NFKC+零宽/双向控制剥离+小写；自 CityCatalog.normalizeBasic 上提，
     *  原处一行委托=去重）。 */
    public static String normalizeBasic(String raw) {
        if (raw == null) {
            return "";
        }
        return java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
                .replaceAll("[​-‏‪-‮⁠﻿]", "")
                .toLowerCase();
    }

    /** CX-F7b：城市最长匹配单原语（键集由调用方传入=各面语义不换）。
     *  归一后取 cities ∪ 别名键（别名键长 ≥2）最长 contains 命中，并列取城市，
     *  别名返回映射值；blocklist 非空且含结果→null；无命中→null。
     *  语义=四站点现行逻辑+归一+blocklist（全角/零宽识别=修复面，登记）。 */
    public static String resolveCity(String text,
                                     java.util.Map<String, String> aliases,
                                     java.util.Collection<String> cities,
                                     java.util.Set<String> blocklist) {
        // CY-E2 op b2：本轮县级命中位清零（仅区域回退本轮再通报）。
        // 审计修复：清位须在空输入早退之前——否则空输入那轮不清，同线程上一轮的县级命中会被误读成“本轮命中”
        LAST_REGION_FULL.remove();
        if (text == null || text.isBlank()) {
            return null;
        }
        String n = normalizeBasic(text);
        // 审计修正（2026-12-06）：键侧同样归一——输入已小写/NFKC，键若含大写或全角字母则永不相等
        // （改造前原文 contains 对 "TPE" 这类键还能命中，改造后反而失配）；长度比较取归一后键长（=命中子串长）。
        String aliasBest = null;
        int aliasBestLen = 0;
        if (aliases != null) {
            for (String k : aliases.keySet()) {
                String nk = normalizeBasic(k);
                if (nk.length() >= 2 && n.contains(nk)
                        && (aliasBest == null || nk.length() > aliasBestLen)) {
                    aliasBest = k;
                    aliasBestLen = nk.length();
                }
            }
        }
        String cityBest = null;
        int cityBestLen = 0;
        if (cities != null) {
            for (String c : cities) {
                String nc = normalizeBasic(c);
                if (!nc.isBlank() && n.contains(nc)
                        && (cityBest == null || nc.length() > cityBestLen)) {
                    cityBest = c;
                    cityBestLen = nc.length();
                }
            }
        }
        String winner;
        if (cityBest != null && (aliasBest == null || cityBestLen >= aliasBestLen)) {
            winner = cityBest;
        } else if (aliasBest != null) {
            winner = aliases.get(aliasBest);
        } else {
            // CY-E2 op4：城市层无命中 → 县域目的地回退钩子（单入口；目录层异常不影响主链）
            return resolveRegion(text);
        }
        if (blocklist != null && !blocklist.isEmpty() && blocklist.contains(winner)) {
            return null;
        }
        return winner;
    }

    /** CY-E2：县域目的地回退——城市层识别不到时调用；由 CityCatalogConfiguration 在目录装配后安装。 */
    private static volatile java.util.function.Function<String, String> regionResolver;

    /** CY-E2 op b2：本轮县级命中全名（resolveCity 入口清位；目录命中通报；供路由层 trace 属性读）。 */
    private static final ThreadLocal<String> LAST_REGION_FULL = new ThreadLocal<>();

    /** CY-D6/E2：目录命中县级全名通报（目录层调用）。 */
    public static void noteRegionFullName(String name) {
        LAST_REGION_FULL.set(name);
    }

    /** CY-E2 op b2：本轮县级命中全名（null=本轮未走县级回退）。 */
    public static String lastRegionMatchName() {
        return LAST_REGION_FULL.get();
    }

    public static void setRegionResolver(java.util.function.Function<String, String> resolver) {
        regionResolver = resolver;
    }

    private static String resolveRegion(String text) {
        java.util.function.Function<String, String> r = regionResolver;
        try {
            return r == null ? null : r.apply(text);
        } catch (RuntimeException e) {
            return null;   // 目录层任何异常都不影响城市识别主链
        }
    }

    /** 城市块名单单源载体（classpath；与 geo/cities-cn.json 同一取数方式，全宿主共享）。 */
    static final String BLOCKLIST_RESOURCE = "/geo/city-match-blocklist.txt";

    private static volatile java.util.Set<String> blocklist;

    /**
     * CX-F7b：城市块名单单源——首次调用读入 classpath 资源 {@link #BLOCKLIST_RESOURCE}
     * （一行一条；# 起头为注释行），全宿主共享一份不可变集合。原唯一载体是 Nacos 一个键、
     * 仅 knowledge 一处消费：冷克隆无块名单（E 类分叉），聊天/写回面要用就得再抄一份。
     * 资源缺失或不可读=空集 + WARN（块名单是抑制面而非正确性前提，不阻断启动）。
     * {@code travel.geo.city-match-blocklist} yml/Nacos 键保留为追加项（有效集 = 资源 ∪ yml/Nacos）。
     */
    public static java.util.Set<String> blocklist() {
        java.util.Set<String> bl = blocklist;
        if (bl == null) {
            synchronized (CityNames.class) {
                bl = blocklist;
                if (bl == null) {
                    bl = loadBlocklist(BLOCKLIST_RESOURCE);
                    blocklist = bl;
                }
            }
        }
        return bl;
    }

    /** 读入面（路径成参=缺失资源分支可测）：去首尾空白，空行与 # 注释行跳过；读取失败整体按空集。 */
    static java.util.Set<String> loadBlocklist(String resourcePath) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        try (java.io.InputStream in = CityNames.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                LOG.warn("[CityNames] 城市块名单资源缺失，按空集: {}", resourcePath);
                return java.util.Set.of();
            }
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                String s = line.trim();
                if (!s.isEmpty() && !s.startsWith("#")) {
                    out.add(s);
                }
            }
        } catch (java.io.IOException e) {
            LOG.warn("[CityNames] 城市块名单资源读取失败，按空集: {} ({})", resourcePath, e.getClass().getSimpleName());
            return java.util.Set.of();
        }
        return out.isEmpty() ? java.util.Set.of() : java.util.Collections.unmodifiableSet(out);
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CityNames.class);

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

