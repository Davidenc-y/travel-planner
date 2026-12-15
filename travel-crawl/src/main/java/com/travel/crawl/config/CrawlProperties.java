package com.travel.crawl.config;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 爬虫配置（F104 骨架）：对应 yml {@code travel.crawl.*}。
 * 仅配置占位；抓取逻辑后续实现时直接注入本类。
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "travel.crawl")
public class CrawlProperties {

    /** 总开关 */
    private boolean enabled = true;

    /** 单源请求最小间隔（毫秒），默认 11 分钟（免费配额 5000/月 测算，F104 2.2/2.5 节） */
    private long minIntervalMs = 660_000L;

    /** 随机退避区间（毫秒），默认 30s~60s */
    private long jitterMinMs = 30_000L;
    private long jitterMaxMs = 60_000L;

    /** 每轮请求上限（月度配额控制，默认 5） */
    @Min(1)
    private int maxRequestsPerRound = 5;

    /** 高德免费月度配额（搜索服务 5000 次/月） */
    @Min(1)
    private int monthlyQuota = 5000;

    /** 配额预警比例（累计到 85% 告警） */
    private double monthlyWarnRatio = 0.85;

    /** 分批轮转：每轮抓取城市数（默认 2） */
    private int batchCitiesPerRound = 2;

    /** 每城每轮最多请求页数（默认 3） */
    private int pageLimitPerCity = 3;

    /** CF-B5：毒丸死信阈值（0_ 文件 drain 未成功 N 轮转 2_dead_ 前缀不再重试；0=旧行为） */
    private int deadLetterThreshold = 3;

    /** CG-A6/R1-4：死信计数时机回滚键——true=旧行为（drain 读取即计数，status 轮询灼烧重试预算）；
     *  false=新行为（仅导入失败计数，读取零副作用，默认）。 */
    private boolean deadLetterCountOnRead = false;

    /** 抓取产物目录（0/1 前缀文件所在目录）；CY-D1：yml 单源（ETL_IMPORT_BASE_DIR 环境键），空=启动即失败 */
    private String fileDir = "";

    /** knowledge 导入地址（读取后调用导入+向量化） */
    private String knowledgeBaseUrl = "http://localhost:8082";

    /** M21-3（SEC-02-04）：knowledge 管理面调用共享密钥（与 knowledge 侧 travel.internal.token 同值）。 */
    private String internalToken = "";

    /** 内部测试接口开关（默认关闭，不对外开放） */
    private boolean testEndpointEnabled = false;

    /** 人工补录接口开关（F110-B Phase 3，默认关闭） */
    private boolean manualEndpointEnabled = false;

    /** 导入去重与更新配置（F104 2.9） */
    private Import importCfg = new Import();

    /** 详情补充源（F115：Wikidata 短描述默认开；HTML 站点补充默认关） */
    private Detail detail = new Detail();

    /** 爬取图片入 MinIO（F104 P1 导入联动，默认开启，失败降级保留原 URL） */
    private Image image = new Image();


    /** 源/队列/配额选择（F110-B） */
    private Sources sources = new Sources();

    /** 错误重试（F110-B） */
    private Retry retry = new Retry();

    /** 熔断（F110-B，复用 travel-core CircuitBreaker） */
    private Circuit circuit = new Circuit();

    /** 执行队列类型（local=进程内+0/1 文件归档；redis=Redis Stream） */
    private String queueType = "local";

    /** CX-F1：无源轮短路开关（默认 true=无可用数据源时本轮跳过且不推进游标；
     *  回退 false=旧行为空页照常推进）。 */
    private boolean roundRequiresSource = true;

    /** 配额类型（local=内存；redis=Redis 持久） */
    private String quotaType = "local";

    /** 官方 API 配置（高德）；@Valid 级联校验嵌套约束（E-148 fail-fast 面） */
    @Valid
    private Amap amap = new Amap();

    /** User-Agent 轮换池 */
    private List<String> userAgents = new ArrayList<>();

    /** CX-E2b：bean 级 @PostConstruct 委托——Spring 生命周期只处理 bean 实例的回调，
     *  内嵌非 bean 对象（Amap）上的 @PostConstruct 与 @Autowired 字段注入都不会被触发
     *  （CV"死接线"第二层实测：目录 bean 恒 null=合并静默跳过）。本委托经 bean 级
     *  ObjectProvider 取目录 bean 后显式传入 Amap，使合并与非空守卫真实执行。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.travel.common.geo.CityCatalog> cityCatalogProvider;

    @jakarta.annotation.PostConstruct
    void mergeAmapCatalog() {
        com.travel.common.geo.CityCatalog catalog =
                cityCatalogProvider == null ? null : cityCatalogProvider.getIfAvailable();
        if (catalog != null) {
            amap.setCityCatalog(catalog);
        }
        amap.mergeCatalogCities();
    }

    @Data
    public static class Amap {
        /** 高德 Web 服务 Key（官网控制台申请后填入） */
        private String webApiKey = "";

        /** 高德地点搜索 API 地址 */
        private String baseUrl = "https://restapi.amap.com/v5/place/text";

        /**
         * 抓取城市清单——E-148（CH-A1/v2.0.9.30）：yml 单源（application.yml
         * {@code travel.crawl.amap.cities}，341 全国地级行政区=覆盖面配置先行，现值 371）；
         * 码内 8 城默认已删+fail-fast（禁双源维护）。Nacos 面扩展=审计段代行。
         */
        // CX-E2b：@NotEmpty 绑定期校验退役（目录模式下绑定时 cities 空=合法中间态，合并后才终态）
        // ——非空守卫改时序：mergeCatalogCities 末尾 fail-fast（同语义错峰，见该方法尾）
        private List<String> cities = new ArrayList<>();

        /** CV-G2b：扩展层键（默认空；catalog enabled 时并入=cities 内联不读） */
        private List<String> citiesExtra = new ArrayList<>();

        public List<String> getCitiesExtra() {
            return citiesExtra;
        }

        public void setCitiesExtra(List<String> citiesExtra) {
            this.citiesExtra = citiesExtra;
        }

        /** CV-G2b：catalog enabled → cities = catalog 四级面（municipality/sar/prefecture/
         *  provinceAdministered）∪ cities-extra；city-adcodes=审计段 generate_city_adcodes.py 面 */
        @jakarta.annotation.PostConstruct
        void mergeCatalogCities() {
            if (cityCatalog == null || !cityCatalog.isEnabled()) {
                // 审计修正（2026-12-06）：目录关闭/缺席时 cities 只能来自 yml 内联——内联表已退役，
                // 原先在这里直接早退，cities 为空却不触发下方守卫=按文档翻开关回退会变成爬虫 0 城静默空转
                if (cities == null || cities.isEmpty()) {
                    throw new IllegalStateException(
                            "travel.crawl.amap.cities is empty and the city catalog is disabled/absent "
                                    + "(inline list retired in CX-E2b): enable geo.city-catalog or configure cities (E-148 single-source)");
                }
                return;
            }
            java.util.LinkedHashSet<String> levels = new java.util.LinkedHashSet<>(
                    java.util.Set.of("municipality", "sar", "prefecture", "provinceAdministered"));
            java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>(citiesExtra);
            for (String name : cityCatalog.cities()) {
                com.travel.common.geo.CityCatalog.Entry e = cityCatalog.byName(name);
                if (e != null && levels.contains(e.level())) {
                    merged.add(name);
                }
            }
            cities = new java.util.ArrayList<>(merged);
            // CX-E2b：合并后非空守卫（原 @NotEmpty 绑定期校验退役——目录模式下绑定时 cities 空=
            // 合法中间态；空=配置缺失 fail-fast，boot 即死不静默，同语义错峰）
            if (cities == null || cities.isEmpty()) {
                throw new IllegalStateException(
                        "travel.crawl.amap.cities must be configured in yml or resolvable via city catalog (E-148 single-source)");
            }
        }

        /** CV-G2b：城市目录（optional 注入面） */
        @org.springframework.beans.factory.annotation.Autowired(required = false)
        private com.travel.common.geo.CityCatalog cityCatalog;

        /** POI 类型（景点） */
        private String types = "110000";

        /** CQ-E2：deriveType 兜底类型（travel.crawl.amap.fallback-type committed 载体；
         *  码内无缺省=缺键使用面 ISE 显性失败，E-33 例外登记：值已 committed 删键即显性优于静默）。 */
        private String fallbackType;

        /** CQ-E2：deriveTags 兜底标签（travel.crawl.amap.fallback-type-label committed 载体；同上）。 */
        private String fallbackTypeLabel;

        /**
         * 城市名→adcode 列表（F109/F110-B：region 优先 adcode，规避中文关键词静默空）。
         * 用 List<Bean> 而非 Map<String,String>（规避 Spring Boot 3.5 非空 String Map 绑定回归）。
         */
        private List<CityAdcode> cityAdcodes = new ArrayList<>();

        /** typecode 前缀→业务标签列表（F110-B tags 推导，可配置覆盖） */
        private List<TypeTag> typeTagMap = new ArrayList<>();

        /** CK-D2c：type→[关键词表] 有序匹配（deriveTags 兜底词族+deriveType 分类词迁入；
         *  空=fail-fast——影响入库 type 正确性禁静默，方案回滚面声明）。 */
        private Map<String, List<String>> typeDeriveRules = new LinkedHashMap<>();

        /** CV-B6（op1）：计分并列优先序（缺省=type-derive-rules 既有顺序）。 */
        private List<String> typeDerivePriority = new ArrayList<>();

        /** CV-B6（op1）：零命中兜底类型（缺省=既有 fallback-type 值面）。 */
        private String typeDeriveFallback;

        public List<String> getTypeDerivePriority() {
            return typeDerivePriority;
        }

        public void setTypeDerivePriority(List<String> typeDerivePriority) {
            this.typeDerivePriority = typeDerivePriority == null
                    ? new ArrayList<>() : typeDerivePriority;
        }

        public String getTypeDeriveFallback() {
            return typeDeriveFallback;
        }

        public void setTypeDeriveFallback(String typeDeriveFallback) {
            this.typeDeriveFallback = typeDeriveFallback;
        }

        public Map<String, List<String>> getTypeDeriveRules() {
            if (typeDeriveRules != null && !typeDeriveRules.isEmpty()) {
                return typeDeriveRules;
            }
            // CW-E7：缺省读 TypeTaxonomy 单源；排除高德一级类目通配词"风景"（风景名胜）防全量误归 NATURE
            Map<String, List<String>> base = com.travel.common.geo.TypeTaxonomy.loadDefault().typeKeywords();
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (String code : typeDerivePriority) {
                List<String> kws = base.get(code);
                if (kws != null) {
                    out.put(code, kws.stream().filter(w -> !"风景".equals(w)).toList());
                }
            }
            return out;
        }

        public void setTypeDeriveRules(Map<String, List<String>> typeDeriveRules) {
            this.typeDeriveRules = typeDeriveRules == null ? new LinkedHashMap<>() : typeDeriveRules;
        }

        /** 周边搜索地址（备胎源） */
        private String aroundBaseUrl = "https://restapi.amap.com/v5/place/around";

        /** 周边搜索半径（米） */
        private int aroundRadius = 50_000;

        /** 便捷访问：city -> adcode */
        public Map<String, String> cityAdcodeMap() {
            Map<String, String> m = new HashMap<>();
            for (CityAdcode c : cityAdcodes) {
                if (c.getCity() != null && c.getAdcode() != null) {
                    m.put(c.getCity(), c.getAdcode());
                }
            }
            return m;
        }

        /** 便捷访问：typecode 前缀 -> tags */
        public Map<String, List<String>> typeTagMapAsMap() {
            Map<String, List<String>> m = new HashMap<>();
            for (TypeTag t : typeTagMap) {
                if (t.getTypeCode() != null) {
                    m.put(t.getTypeCode(), t.getTags() == null ? List.of() : t.getTags());
                }
            }
            return m;
        }

        @Data
        public static class CityAdcode {
            private String city;
            private String adcode;
        }

        @Data
        public static class TypeTag {
            private String typeCode;
            private List<String> tags = new ArrayList<>();
        }
    }

    @Data
    public static class Import {
        /** 爬虫刷新是否启用 upsert（true=已存在按 name+city 更新） */
        private boolean updateExisting = true;

        /** 别名表（归一化去重）：规范名 → 别名列表，如 故宫博物院 → 故宫 */
        private Map<String, String> aliasMap = new HashMap<>();
    }

    @Data
    public static class Detail {
        /** 每批（单次管道 process 调用）最多补全条目数，控制单轮时长（默认 10） */
        private int maxItemsPerBatch = 10;

        /** Wikidata 短描述补充源（CC0，默认开） */
        private Wikidata wikidata = new Wikidata();

        /** HTML 站点补充源（默认关；仅未来合规站点接入时开启） */
        private Html html = new Html();
    }

    @Data
    public static class Wikidata {
        /**
         * 补充源开关（F115 设计/F123 默认关）：本网络对 wikidata.org TLS 丢包，
         * 默认关闭保持“纯高德 POI”行为；网络环境可访问时改回 true 即可启用。
         */
        private boolean enabled = false;

        /** Wikidata 服务基址（API 与实体数据均在此域名） */
        private String baseUrl = "https://www.wikidata.org";

        /** 官方要求：UA 必须含项目名与联系方式（WD 政策） */
        private String userAgent = "travel-planner-crawler/1.0 (contact: travel-planner@example.com)";

        /** 请求最小间隔（毫秒），Wikidata 官方要求 ≥1 req/s，默认 1.2s */
        private long minIntervalMs = 1200;

        /** 单请求超时（毫秒） */
        private int timeoutMs = 30_000;

        /** TCP 连接超时（毫秒）；wikidata.org 在部分网络下连接极慢，需放宽 */
        private int connectTimeoutMs = 20_000;

        /** wbsearchentities 返回候选上限 */
        private int maxSearchResults = 3;

        /** 本地 LRU 缓存开关 */
        private boolean cacheEnabled = true;

        /** 缓存容量 */
        private int cacheMaxSize = 256;

        /** 缓存 TTL（天），默认 7 天 */
        private int cacheTtlDays = 7;

        /**
         * JDK HttpClient 失败时是否降级用 curl 子进程（F115 实证：
         * 部分网络对 wikidata.org 的 Java TLS ClientHello 指纹丢包，curl/Schannel 可通）。
         */
        private boolean fallbackCurlEnabled = true;

        /** curl 可执行文件（Windows 自带 curl.exe；Linux 通常为 /usr/bin/curl） */
        private String curlPath = "curl";

        /** curl 单请求超时（毫秒） */
        private int curlTimeoutMs = 40_000;

        /**
         * 抓取模式：curl=直接 curl（默认；本网络 Java TLS 指纹被 wikidata.org 丢包，实证见 F118）；
         * auto=JDK HttpClient 优先失败后 curl；jdk=仅 JDK HttpClient（不降级）。
         */
        private String fetchMode = "curl";
    }

    @Data
    public static class Html {
        /** HTML 详情补充开关（默认关闭） */
        private boolean enabled = false;

        /** 详情检索地址模板（{name}/{city} 占位） */
        private String siteUrl = "";

        /** 单站请求最小间隔（毫秒），默认 2s */
        private long minIntervalMs = 2000;
    }

    @Data
    public static class Image {
        /** 抓取图片上传 MinIO 开关（经 knowledge /api/v1/files/images） */
        private boolean uploadEnabled = true;

        /** 单张图片最大字节数（默认 5MB） */
        private long maxBytes = 5L * 1024 * 1024;

        /** 下载/上传超时（毫秒，默认 15s） */
        private int timeoutMs = 15_000;

        /** 图片下载+转存并行度（F119，默认 4，范围 1~8） */
        private int parallelism = 4;

        /**
         * CY-B4：图片下载器（jdk=JDK HttpClient 旧行为；pinned-tls=固定 IP+域名 TLS 的 HttpClient5）。
         * CY 裁决 6（2026-12-15）：缺省 jdk → pinned-tls。实弹 25/25 张图：jdk 路径对 HTTPS 图床按 IP 直连
         * 证书不匹配、一张也转存不了；pinned-tls 25/25。冷克隆、Nacos 与真实运行形态三面取齐。
         */
        private String downloader = "pinned-tls";

        /** CK-E7：DNS rebinding 固定解析（解析一次 IP→IP 直连，判连原子闭 TOCTOU 主窗；
         *  pinned 下载失败回退域名直连+WARN=BY-4d 在册残余窗；false=回现行为） */
        private boolean pinDnsEnabled = true;

        /** CM-C4（E-164）：pinned 回退 fail-closed——true 时三处回退改计数+放弃该图
         *  （CN-K4：committed false→true=审计代行 2026-11-14 授权；BY-4d：彻底修=
         *  自定义 DnsResolver 列为不做项）
         *  （零域名直连=零二次外连，残余窗闭合）；false=域名直连原路径字节等价
         *  （默认 false=生产行为零变化，开启归审计段实测）。 */
        private boolean pinFallbackFailClosed = true; // CN-K4：false→true（committed 同值=G2a 单源载体语义；回退=两载体回 false）
    }

    @Data
    public static class Sources {
        /** Mock 数据源开关（离线回归用） */
        private boolean mockEnabled = false;

        /** CQ-E2：mock 记录 city 空兜底（travel.crawl.sources.mock-default-city committed 载体；
         *  码内无缺省=缺键使用面 ISE 显性失败，E-33 例外登记同面）。 */
        private String mockDefaultCity;

        /** 周边搜索备胎源开关（默认关） */
        private boolean aroundEnabled = false;

        /** 城市中心坐标列表（city -> "lng,lat"，周边源用；List<Bean> 绑定） */
        private List<CityCenter> cityCenters = new ArrayList<>();

        /** 便捷访问：city -> location */
        public Map<String, String> cityCenterMap() {
            Map<String, String> m = new HashMap<>();
            for (CityCenter c : cityCenters) {
                if (c.getCity() != null && c.getLocation() != null) {
                    m.put(c.getCity(), c.getLocation());
                }
            }
            return m;
        }

        @Data
        public static class CityCenter {
            private String city;
            private String location;
        }
    }

    @Data
    public static class Retry {
        /** 失败重试次数（CUQPS/网络等，每次仍计配额） */
        private int maxRetries = 2;

        /** 退避基数（毫秒），按 1s/3s 指数递增 */
        private long retryBackoffBaseMs = 1000;
    }

    @Data
    public static class Circuit {
        /** 连续失败阈值 */
        private int failureThreshold = 3;

        /** 统计窗口（毫秒） */
        private long windowMs = 60_000;

        /** 熔断时长（毫秒） */
        private long openTimeoutMs = 15_000;
    }
}
