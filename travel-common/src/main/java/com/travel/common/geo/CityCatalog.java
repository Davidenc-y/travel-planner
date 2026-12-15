package com.travel.common.geo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * CV-G2a：权威城市数据集单源（民政部·国家地名信息库快照确定性生成产物装载）。
 *
 * <p>开关 {@code travel.geo.city-catalog.enabled}（默认 false=完全旧行为=不装载数据集）；
 * true 时启动期一次性装载 classpath {@code geo/cities-cn.json}（权威层：34 省级单列 +
 * 392 城市）与 {@code geo/cities-cn-county.json}（扩展层：364 县级市）→ 不可变表。
 * 缺资源文件 → fail-fast（IllegalStateException，E-15）。
 *
 * <p>设计约束：①省名不进城市识别表（cities() 只取 cities 层 shortName——省名当城市
 * 过滤会零召回）②台湾补充条目 adcode=null（权威源资料暂缺不杜撰）③amapAdcodeOf
 * 条目无该字段时回落 adcode（四直辖市爬虫面）。</p>
 */
public class CityCatalog {

    /** 单条城市/省级条目（不可变面）。 */
    public record Entry(String name, String shortName, String pinyin, String type,
                        Integer adcode, String level, Integer amapAdcode) {
    }

    private final boolean enabled;

    private final Map<String, Entry> citiesByName;

    private final Map<String, Entry> provincesByName;

    private final Map<String, Entry> countyByName;

    /** CY-E2：县级行政区条目（县/自治县/旗/区 → 所属地级市短名）。 */
    public record RegionEntry(String name, String shortName, String type, Integer adcode,
                              Integer parentAdcode, String parentName, String provinceName) {
    }

    /** CY-E2：县域目的地层（全名唯一表 + 唯一短名表；建表规则见构造器装载段）。 */
    private final Map<String, RegionEntry> regionByFullName;
    private final Map<String, RegionEntry> regionByUniqueShort;

    private final Map<Integer, Entry> byAdcode;

    public CityCatalog(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            citiesByName = Map.of();
            provincesByName = Map.of();
            countyByName = Map.of();
            regionByFullName = Map.of();
            regionByUniqueShort = Map.of();
            byAdcode = Map.of();
            matchKeys = Set.of();
            return;
        }
        try {
            ObjectMapper mapper = com.travel.common.util.JsonUtils.getMapper();
            JsonNode base = readResource("/geo/cities-cn.json", mapper);
            JsonNode county = readResource("/geo/cities-cn-county.json", mapper);
            JsonNode regions = readResource("/geo/counties-cn.json", mapper);

            Map<String, Entry> cities = new LinkedHashMap<>();
            Map<String, Entry> provinces = new LinkedHashMap<>();
            Map<Integer, Entry> byAd = new LinkedHashMap<>();
            fill(base.get("cities"), cities, byAd);
            fill(base.get("provinces"), provinces, byAd);

            Map<String, Entry> countyMap = new LinkedHashMap<>();
            fill(county.get("countyLevelCities"), countyMap, byAd);

            citiesByName = Collections.unmodifiableMap(cities);
            provincesByName = Collections.unmodifiableMap(provinces);
            countyByName = Collections.unmodifiableMap(countyMap);
            byAdcode = Collections.unmodifiableMap(byAd);

            // CY-E2 op a2：县域目的地层装载——①全名表只收全名在数据集内唯一的条目（全名重复的
            // 28 个如朝阳区/通州区等不进表，歧义不认）；②短名表只收 unique=true 且短名非空的条目。
            // 键先过 normalizeBasic 再入表；资源缺失/解析失败=同既有两层 fail-fast（本 try 外抛）。
            Map<String, RegionEntry> regionFull = new LinkedHashMap<>();
            Map<String, RegionEntry> regionShort = new LinkedHashMap<>();
            Map<String, Integer> fullNameSeen = new LinkedHashMap<>();
            for (com.fasterxml.jackson.databind.JsonNode r : regions.get("counties")) {
                String name = r.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                fullNameSeen.merge(name, 1, Integer::sum);
            }
            for (com.fasterxml.jackson.databind.JsonNode r : regions.get("counties")) {
                String name = r.path("name").asText("");
                if (name.isBlank() || fullNameSeen.getOrDefault(name, 0) != 1) {
                    continue;
                }
                RegionEntry entry = new RegionEntry(name, r.path("shortName").asText(""),
                        r.path("type").asText(""), r.path("adcode").isInt() ? r.path("adcode").asInt() : null,
                        r.path("parentAdcode").isInt() ? r.path("parentAdcode").asInt() : null,
                        r.path("parentName").asText(""), r.path("provinceName").asText(""));
                regionFull.put(normalizeBasic(name), entry);
                boolean unique = r.path("unique").asBoolean(false);
                String shortName = r.path("shortName").asText("");
                if (unique && !shortName.isBlank()) {
                    regionShort.put(normalizeBasic(shortName), entry);
                }
            }
            regionByFullName = Collections.unmodifiableMap(regionFull);
            regionByUniqueShort = Collections.unmodifiableMap(regionShort);
            initMatchKeys();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(
                    "CV-G2a：城市数据集装载失败（geo/cities-cn.json 缺资源文件=E-15 fail-fast）", e);
        }
    }

    private static JsonNode readResource(String path, ObjectMapper mapper) throws java.io.IOException {
        InputStream in = CityCatalog.class.getResourceAsStream(path);
        if (in == null) {
            throw new java.io.FileNotFoundException("classpath" + path);
        }
        return mapper.readTree(in);
    }

    private static void fill(JsonNode array, Map<String, Entry> into, Map<Integer, Entry> byAd) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode n : array) {
            Integer adcode = n.path("adcode").isNull() || n.path("adcode").isMissingNode()
                    ? null : n.path("adcode").asInt();
            Integer amap = n.path("amapAdcode").isNull() || n.path("amapAdcode").isMissingNode()
                    ? null : n.path("amapAdcode").asInt();
            Entry e = new Entry(
                    n.path("name").asText(),
                    n.path("shortName").asText(),
                    n.path("pinyin").asText(),
                    n.path("type").asText(),
                    adcode,
                    n.path("level").asText(),
                    amap);
            into.put(e.shortName(), e);
            if (e.adcode() != null) {
                byAd.put(e.adcode(), e);
            }
        }
    }

    /** 数据集开关（false=完全旧行为面）。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 城市识别名集（cities 层 shortName；**不含省名**）。 */
    public Set<String> cities() {
        return citiesByName.keySet();
    }

    /** 省级名集（单列面）。 */
    /** CY-E2：县域层数量（全名唯一表大小）。 */
    public int regionCount() {
        return regionByFullName.size();
    }

    /** CY-E2：县域层全名集合（唯一全名；重复名不进表）。 */
    public Set<String> regionFullNames() {
        return regionByFullName.keySet();
    }

    /**
     * CY-E2：县域目的地解析——返回该县级行政区所属的地级市短名；识别不到返回 null。
     * 规则：①全名（带 县/区/旗 后缀且全国唯一）被文本包含即认，多个命中取更长者；
     *      ②唯一短名必须“紧邻出行语境”才认——短名之前紧贴 contextPrefixes 之一，或之后紧贴
     *        contextSuffixes 之一，或之后紧跟“N天/N日…游/行”；短名并列且等长=不认。
     */
    public String resolveRegionDestination(String text, java.util.Set<String> contextPrefixes,
                                           java.util.Set<String> contextSuffixes) {
        if (text == null || text.isBlank() || !enabled || regionByFullName.isEmpty()) {
            return null;
        }
        String n = normalizeBasic(text);
        String bestKey = null;
        RegionEntry best = null;
        for (Map.Entry<String, RegionEntry> e : regionByFullName.entrySet()) {
            String key = normalizeBasic(e.getKey());
            if (n.contains(key) && (best == null || key.length() > bestKey.length())) {
                bestKey = key;
                best = e.getValue();
            }
        }
        if (best != null) {
            com.travel.common.util.CityNames.noteRegionFullName(best.name());   // CY-E2 op b2：全名通报
            return best.parentName();
        }
        boolean ambiguous = false;
        for (Map.Entry<String, RegionEntry> e : regionByUniqueShort.entrySet()) {
            String key = normalizeBasic(e.getKey());
            int at = n.indexOf(key);
            if (at < 0) {
                continue;
            }
            String before = n.substring(Math.max(0, at - 4), at);
            String after = n.substring(at + key.length());
            boolean contextual = contextPrefixes.stream().anyMatch(before::endsWith)
                    || contextSuffixes.stream().anyMatch(after::startsWith)
                    || after.matches("^(半|[一二两三四五六七八九十\\d]+)(天|日).{0,3}(游|行|旅).*");
            if (!contextual) {
                continue;
            }
            if (best == null || key.length() > bestKey.length()) {
                bestKey = key;
                best = e.getValue();
                ambiguous = false;
            } else if (key.length() == bestKey.length() && !key.equals(bestKey)) {
                ambiguous = true;
            }
        }
        if (best != null && !ambiguous) {
            com.travel.common.util.CityNames.noteRegionFullName(best.name());   // CY-E2 op b2：全名通报
        }
        return best == null || ambiguous ? null : best.parentName();
    }

    public Set<String> provinces() {
        return provincesByName.keySet();
    }

    /** 扩展层（县级市）名集。 */
    public Set<String> county() {
        return countyByName.keySet();
    }

    public Entry byName(String shortName) {
        return citiesByName.get(shortName);
    }

    /**
     * CV 审计（G2 开关评估实弹抓出）："仅省名"判定——文本等于某省级条目的短名或全称，且不等于任何
     * 城市条目的短名/全称（四个直辖市两集并存=不算仅省名）。省名不是城市过滤值：库内景点存地级市名，
     * 用"海南"过滤会零召回。
     */
    public boolean isProvinceOnly(String text) {
        if (text == null || text.isBlank() || !enabled) {
            return false;
        }
        for (Entry e : citiesByName.values()) {
            if (text.equals(e.shortName()) || text.equals(e.name())) {
                return false;
            }
        }
        for (Entry e : provincesByName.values()) {
            if (text.equals(e.shortName()) || text.equals(e.name())) {
                return true;
            }
        }
        return false;
    }

    public Entry adcodeOf(int adcode) {
        return byAdcode.get(adcode);
    }

    /** 高德 adcode（条目无该字段时回落 adcode——四直辖市爬虫面）。 */
    public Integer amapAdcodeOf(String shortName) {
        Entry e = citiesByName.get(shortName);
        if (e == null) {
            return null;
        }
        return e.amapAdcode() != null ? e.amapAdcode() : e.adcode();
    }

    // ==================== CV-G3：城市识别健壮性（robust 面） ====================

    /** resolve 选项（健壮面参数载体；null 字段=该面关闭）。 */
    public static final class ResolveOptions {
        final java.util.Set<String> blocklist;
        final java.util.Set<String> poiNames;
        final java.util.Map<String, String> aliases;
        /** CW-E3：POI 归属城市索引（poi 名 → 归属城市；命中更长 POI 名时改判归属城市）。 */
        final java.util.Map<String, java.util.List<PoiCity>> poiIndex;

        private ResolveOptions(java.util.Set<String> blocklist,
                               java.util.Set<String> poiNames,
                               java.util.Map<String, String> aliases,
                               java.util.Map<String, java.util.List<PoiCity>> poiIndex) {
            this.blocklist = blocklist;
            this.poiNames = poiNames;
            this.aliases = aliases;
            this.poiIndex = poiIndex;
        }

        public static ResolveOptions of(java.util.Set<String> blocklist,
                                        java.util.Set<String> poiNames,
                                        java.util.Map<String, String> aliases) {
            return new ResolveOptions(blocklist, poiNames, aliases, java.util.Map.of());
        }

        /** CW-E3：带 POI 归属城市索引的重载（null=旧行为=丢弃信号）。 */
        public static ResolveOptions of(java.util.Set<String> blocklist,
                                        java.util.Set<String> poiNames,
                                        java.util.Map<String, String> aliases,
                                        java.util.Map<String, java.util.List<PoiCity>> poiIndex) {
            return new ResolveOptions(blocklist, poiNames, aliases, poiIndex);
        }
    }

    /** CW-E3：POI → 归属城市（#130；归属唯一时改判，不唯一丢弃）。 */
    public record PoiCity(String poi, String city) {}
    /** G2a 简面： cities 层最长 contains 匹配（含全称键），无命中=null。 */
    public String resolve(String text) {
        if (text == null || text.isBlank() || !enabled) {
            return null;
        }
        String n = normalizeBasic(text);
        String best = null;
        for (String key : matchKeys) {
            if (n.contains(key) && (best == null || key.length() > best.length())) {
                best = key;
            }
        }
        return best == null ? null : canonical(best);
    }

    /** G3 健壮面：归一前置+单字别名禁用+块名单+POI 名抑制（options 非 robust 字段=关闭）。 */
    public String resolve(String text, ResolveOptions o) {
        if (!enabled) {
            return null;
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        String n = normalizeBasic(text);
        // CX-F7b：候选段=单原语委托（原语内部归一；键集=cities 匹配键 ∪ 别名键
        //（robust：单字别名键禁用语义保持——原语对别名键 ≥2 过滤））；canonical 映射不变。
        String winner = com.travel.common.util.CityNames.resolveCity(
                text, o == null ? null : o.aliases, matchKeys, null);
        if (winner == null) {
            return null;
        }
        if (matchKeys.contains(winner)) {
            winner = canonical(winner); // 城市键→规范名；别名目标保持（旧行为逐字）
        }
        // POI 名抑制：胜出城市串被更长的已知 POI 名完整包含 →
        // CW-E3（#130）+ CW 审计修复：当调用方仅传 poiIndex 未显式传 poiNames 时，直接以 poiIndex.keySet()
        // 作为候选 POI 名集，消除生产链传 poiNames=null 导致整块改判逻辑永不可达的死代码缺陷；
        // 比较统一走 normalizeBasic(poi) 防大小写失配。
        if (o != null) {
            Set<String> candidatePois = (o.poiNames != null && !o.poiNames.isEmpty())
                    ? o.poiNames
                    : (o.poiIndex != null && !o.poiIndex.isEmpty() ? o.poiIndex.keySet() : null);
            if (candidatePois != null) {
                for (String poi : candidatePois) {
                    if (poi == null || poi.isEmpty()) {
                        continue;
                    }
                    String np = normalizeBasic(poi);
                    if (np.length() > winner.length() && np.contains(winner) && n.contains(np)) {
                        if (o.poiIndex != null && !o.poiIndex.isEmpty()) {
                            java.util.List<PoiCity> owners = o.poiIndex.get(poi);
                            if (owners == null) {
                                owners = o.poiIndex.get(np);
                            }
                            if (owners != null && owners.size() == 1) {
                                return owners.get(0).city();
                            }
                        }
                        return null;
                    }
                }
            }
        }
        // 块名单：胜出词命中黑名单 → 丢弃
        if (o != null && o.blocklist != null && o.blocklist.contains(winner)) {
            return null;
        }
        return winner;
    }

    /** 基础归一（NFKC+零宽族剥离+小写；无 core 依赖=独立面，繁简折叠面归调用方归一前置） */
    private static String normalizeBasic(String raw) {
        if (raw == null) {
            return "";
        }
        return java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\u200B-\u200F\u202A-\u202E\u2060\uFEFF]", "")
                .toLowerCase();
    }

    /** 匹配键集（robust 装载面：短名∪全称；城市层 only）。 */
    private Set<String> matchKeys = Set.of();

    /** 匹配键 → 规范短名（CV 审计修复：全称键命中须归一为短名——库内 city 值=短名，
     *  返回"杭州市"会直接成为过滤条件导致零召回）。 */
    private Map<String, String> canonicalByKey = Map.of();

    /** G3：robust 匹配键初始化（短名∪全称； enabled 时调用一次）。 */
    public void initMatchKeys() {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        Map<String, String> canonical = new LinkedHashMap<>();
        for (Map.Entry<String, Entry> e : citiesByName.entrySet()) {
            keys.add(e.getKey());
            canonical.put(e.getKey(), e.getKey());
            if (e.getValue().name() != null) {
                keys.add(e.getValue().name());
                canonical.put(e.getValue().name(), e.getKey());
            }
        }
        this.matchKeys = Collections.unmodifiableSet(keys);
        this.canonicalByKey = Collections.unmodifiableMap(canonical);
    }

    /** 匹配键 → 规范短名（非目录键=原样）。 */
    private String canonical(String key) {
        return canonicalByKey.getOrDefault(key, key);
    }
}
