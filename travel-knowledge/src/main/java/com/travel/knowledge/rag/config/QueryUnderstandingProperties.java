package com.travel.knowledge.rag.config;

import org.springframework.validation.annotation.Validated;
import jakarta.annotation.PostConstruct;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 查询理解配置（F44/P3：清单与开关配置化）。
 *
 * <p>对应 yml：{@code travel.rag.query-understanding.*}。</p>
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "travel.rag.query-understanding")
public class QueryUnderstandingProperties {

    /** LLM 结构化抽取开关；false 时仅用启发式（零 LLM 成本） */
    private boolean enabled = true;

    /** 意图缓存容量（LRU），0 表示不缓存 */
    @Min(1)
    private int cacheSize = 256;

    /** AN-1 QU 并发帽：在途 LLM 抽取信号量上限；0=不限（E-33 现状字节等价，默认关） */
    @Min(0)
    private int maxConcurrentLlm = 0;

    /** AN-1 QU 调用超时：单次 LLM 抽取限时毫秒；0=不限（E-33 现状字节等价，默认关） */
    @Min(0)
    private int llmTimeoutMs = 0;

    /**
     * 城市清单（启发式兜底与过滤使用）——E-148（CH-A1/v2.0.9.30）：yml 单源
     * （application.yml {@code travel.rag.query-understanding.cities}，361→373 识别宇宙 CI-B5/CJ-audit2）；
     * 码内默认空化+fail-fast（原 BW-10④ 代码侧单源 text.CityNames 已删除，禁双源维护）。
     */
    /** CW-E1：目录开启时由 CityCatalog ∪ citiesExtra 填充；直构测试未触发 @PostConstruct 时若 cities 空且 citiesExtra 非空则懒合并。 */
    private List<String> cities = new ArrayList<>();

    public List<String> getCities() {
        if ((cities == null || cities.isEmpty()) && citiesExtra != null && !citiesExtra.isEmpty()) {
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(
                    new com.travel.common.geo.CityCatalog(true).cities());
            merged.addAll(citiesExtra);
            cities = new java.util.ArrayList<>(merged);
        }
        return cities;
    }

    /** CV-G2b：扩展层键（默认空；catalog enabled 时并入=cities 内联不读） */
    private List<String> citiesExtra = new ArrayList<>();

    public List<String> getCitiesExtra() {
        return citiesExtra;
    }

    public void setCitiesExtra(List<String> citiesExtra) {
        this.citiesExtra = citiesExtra;
    }

    /** CJ-D4→CK-D2c（G-29）：名称型查询定位词（yml 单源 travel.rag.query-understanding.locate-words；
     *  码内默认删+@NotEmpty 镜像 cities 模式；显式 yml 清空=启动失败）。 */
    @NotEmpty(message = "travel.rag.query-understanding.locate-words must be configured in yml (E-148 single-source)")
    private List<String> locateWords = new ArrayList<>();

    /** CL-C9：后缀单源（键 travel.rag.query-understanding.city-suffixes，committed 显式值=单源载体；
     *  CO-C2（2026-11-14）：码内默认空化=E-175 三选一取③删默认走 fail-fast（原"同值兜底"缺
     *  等值闸且已真漂移——默认 7 项缺 yml 首项"特别行政区"；E-148 同款：cities/locateWords
     *  已先行空化+@NotEmpty）；直构/冷绑定路径空表→消费面 suffixes() ISE 显性失败优于静默缺词；
     *  bean 路径 yml committed 8 项恒覆盖零行为变化）。 */
    private List<String> citySuffixes = new ArrayList<>();

    /** CL-C9：城市别名 raw 对（键 travel.rag.query-understanding.city-aliases，形态="别名=规范城"数组——
     *  Map 块绑定=loader 展平 converter 缺失面+k=v 披露；解析视图=cityAliasMap() 懒解析）。 */
    private List<String> cityAliases = new ArrayList<>();

    private volatile java.util.Map<String, String> cityAliasMapView;

    /** 解析视图（懒解析+k=v 格式容错：无 '=' 项跳过=宽松非 fail；与 Lombok get/setCityAliases 无冲突）。 */
    public java.util.Map<String, String> cityAliasMap() {
        java.util.Map<String, String> parsed = cityAliasMapView;
        if (parsed == null) {
            parsed = com.travel.common.geo.CityAliases.parse(cityAliases); // CV-H6⑤：解析单点
            cityAliasMapView = parsed;
        }
        return parsed;
    }

    /**
     * 免票词（freeOnly 启发式 + RagFilterBuilder.stripFreeWords 共用）——E-148（CH-A5⑤）：
     * yml 单源（free-ticket-keywords），原 QU/RFB 双写硬编码删除。
     */
    @NotEmpty(message = "travel.rag.query-understanding.free-ticket-keywords must be configured in yml (E-148)")
    private List<String> freeTicketKeywords = new ArrayList<>();

    /** 类型 → 触发关键词（启发式兜底）——E-148（CH-A2）：yml 单源（type-keywords），码内初始化块已删 */
    private Map<String, List<String>> typeKeywords = new LinkedHashMap<>();

    /** CV-G4b：型→展示标签单源（yml type-labels；原前端 constants ATTRACTION_TYPE_LABELS retired） */
    private Map<String, String> typeLabels = new LinkedHashMap<>();

    /**
     * M8-2：type 同义词表（M7-8 幻觉校验用，与 typeKeywords 单源合并）。
     *
     * <p>消除「配置 + 代码硬编码」双源词表：原 QueryUnderstandingService.TYPE_SYNONYMS
     * 静态 Map 迁 yml（CH-A2 起 application.yml type-synonyms 为唯一源），码内初始化块已删。</p>
     */
    private Map<String, List<String>> typeSynonyms = new LinkedHashMap<>();

    /** CW-E7：缺省从 TypeTaxonomy 单源装载，yml 显式配置时按覆盖优先。 */
    public Map<String, List<String>> getTypeKeywords() {
        return (typeKeywords == null || typeKeywords.isEmpty())
                ? com.travel.common.geo.TypeTaxonomy.loadDefault().typeKeywords()
                : typeKeywords;
    }

    public Map<String, String> getTypeLabels() {
        return (typeLabels == null || typeLabels.isEmpty())
                ? com.travel.common.geo.TypeTaxonomy.loadDefault().typeLabels()
                : typeLabels;
    }

    public Map<String, List<String>> getTypeSynonyms() {
        return (typeSynonyms == null || typeSynonyms.isEmpty())
                ? com.travel.common.geo.TypeTaxonomy.loadDefault().typeSynonyms()
                : typeSynonyms;
    }

    /** E-148（CH-A2）fail-fast：六型词表必配且非空（yml 缺失/删词即启动失败，禁静默空词表面） */
    /** CV-G2b：catalog enabled → cities = CityCatalog.cities() ∪ cities-extra（校验前合并） */
    @PostConstruct
    void mergeCatalogCities() {
        if (cityCatalog != null && cityCatalog.isEnabled()) {
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(cityCatalog.cities());
            if (citiesExtra != null) {
                merged.addAll(citiesExtra);
            }
            cities = new java.util.ArrayList<>(merged);
        } else if (cities == null || cities.isEmpty()) {
            throw new IllegalStateException(
                    "travel.rag.query-understanding.cities must be configured when city-catalog is disabled");
        }
    }

    /** CV-G2b：城市目录（optional 注入面） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.geo.CityCatalog cityCatalog;

    /** CV-G4a：必填类型集=type-keywords 键集（配置驱动；REQUIRED_TYPES 码内常量 retired） */
    @PostConstruct
    void validateTypeKeywordsNonEmpty() {
        // CJ-D4：locate-words fail-fast 非空（显式 yml 清空=启动失败；字段默认=迁移前 5 词同值）
        if (locateWords == null || locateWords.isEmpty()) {
            throw new IllegalStateException(
                    "travel.rag.query-understanding.locate-words 未配置或为空——名称型查询定位词已收敛为配置单源");
        }
        List<String> missing = typeKeywords.keySet().stream()
                .filter(t -> typeKeywords.get(t) == null || typeKeywords.get(t).isEmpty()
                        || typeSynonyms.get(t) == null || typeSynonyms.get(t).isEmpty())
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "travel.rag.query-understanding type-keywords/type-synonyms missing or empty for types: "
                            + missing + " (E-148 single-source)");
        }
    }
}
