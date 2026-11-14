package com.agentic.framework.rag.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.Valid;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 框架 RAG 配置属性（BG-3，前缀 {@code agentic.rag.*}——E-71 全覆盖铁律；外观类）。
 *
 * <p>外观语义（方案 BG-3 修订）：只镜像跨旧类的顶层旋钮，细粒度字段仍归三旧类——
 * RagRetrievalProperties({@code 迁移期旧键*})/QueryUnderstandingProperties
 * ({@code 迁移期旧键*})
 * 保留不删（红线⑬ 禁删防断链），既有 @Autowired 注入点不受影响。缺省值与对应旧键缺省
 * 严格相等（语义镜像零漂移）。既有部署旧键经 BG-5 兼容层双读继续生效（§六：同一决策点
 * 禁混用两种机制）。web-search/source-registry 两附属前缀不纳入本外观面（后续批按需扩展）。</p>
 * QualityProperties({@code 迁移期旧键*}) 已随 BK-1a 迁宿主业务模块（键名前缀不变，业务模块合法）。
 * RagRetrievalProperties/QueryUnderstandingProperties 亦已随 BK-1c 迁宿主业务模块（rag.config）；本类镜像字段经 BG-5 兼容层双读旧键继续生效。
 * R4（BO-2a）：webSearch 嵌套镜像新增（原"两附属前缀不纳入"裁定由 BO 批 R4 反转）——
 * WebSearchProperties({@code 迁移期旧键*}) 字段逐字迁入含 ProviderProperties
 * 与行为方法；消费方迁移与 legacy 终删按 E-103 时序随 BO-2a 下半段/BO-2b。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Validated
@ConfigurationProperties(prefix = "agentic.rag")
public class AgenticRagProperties {

    /** 框架 RAG 装配总开关（缺省 true=现状开；复合注解 @ConditionalOnAgenticRag 同源消费）。 */
    private boolean enabled = true;

    /** 质量门旋钮镜像（travel.rag.quality.enabled 缺省 false——E-33 现状等价）。 */
    private boolean qualityEnabled = false;

    /** 查询理解旋钮镜像（travel.rag.query-understanding.enabled 缺省 true）。 */
    private boolean queryUnderstandingEnabled = true;

    /** 规划扩查旋钮镜像（travel.rag.retrieval.planning-expansion-enabled 缺省 false）。 */
    private boolean planningExpansionEnabled = false;

    /** BV-8：graph bean/lifecycle switch; missing=true preserves the previous component. */
    private boolean graphEnabled = true;

    /** BV-8：daily refresh cron used by SmartLifecycle (no @Scheduled host coupling). */
    private String graphRefreshCron = "0 30 3 * * ?";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isQualityEnabled() {
        return qualityEnabled;
    }

    public void setQualityEnabled(boolean qualityEnabled) {
        this.qualityEnabled = qualityEnabled;
    }

    public boolean isQueryUnderstandingEnabled() {
        return queryUnderstandingEnabled;
    }

    public void setQueryUnderstandingEnabled(boolean queryUnderstandingEnabled) {
        this.queryUnderstandingEnabled = queryUnderstandingEnabled;
    }

    public boolean isPlanningExpansionEnabled() {
        return planningExpansionEnabled;
    }

    public void setPlanningExpansionEnabled(boolean planningExpansionEnabled) {
        this.planningExpansionEnabled = planningExpansionEnabled;
    }

    public boolean isGraphEnabled() {
        return graphEnabled;
    }

    public void setGraphEnabled(boolean graphEnabled) {
        this.graphEnabled = graphEnabled;
    }

    public String getGraphRefreshCron() {
        return graphRefreshCron;
    }

    public void setGraphRefreshCron(String graphRefreshCron) {
        this.graphRefreshCron = graphRefreshCron;
    }

    /** webSearch 嵌套镜像（R4/BO-2a；键 {@code agentic.rag.web-search.*}，relaxed binding 承接）。 */
    @Valid
    private final WebSearch webSearch = new WebSearch();

    /** BW-10⑨：QU 文本缓存（键 agentic.rag.query-cache.*，默认=原 @Value 现值） */
    private final QueryCache queryCache = new QueryCache();

    /** BW-10⑨：协衡开关（键 agentic.rag.query-coalesce.enabled） */
    private final QueryCoalesce queryCoalesce = new QueryCoalesce();

    /** CK-C3（G-23 遮蔽语义消灭）：检索增强单选键（键 agentic.rag.query.augmenter；
     *  技术名枚举 llm-expand|hyde|both|none 中立；默认 llm-expand=现行为；
     *  业务面写 迁移期旧键 经 NamespaceBridge 投影，N-2 Nacos 归审计段）。 */
    private final QueryAugment queryAugment = new QueryAugment();

    public QueryAugment getQueryAugment() {
        return queryAugment;
    }

    /** CK-C3：单选模式承载（@ConfigurationProperties 逐调用读=热更面）。 */
    public static class QueryAugment {
        private String mode = "llm-expand";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }
    }

    /** BW-10⑨：协衡 join 超时（键 agentic.rag.coalesce-join-timeout-ms，顶层=原键路径保持） */
    private long coalesceJoinTimeoutMs = 4000;

    /** BW-10⑪/CN-F3：primary attr 键名（键 travel.rag.primary-attr-key；旧键
     * travel.rag.city-attr-key 双读桥一版本——合并 getter 兼容读，删除版本注明）。 */
    private String primaryAttrKey = ""; // CM-E6：默认空化=图启用时空值 fail-fast 面（业务 kn.yml 显式承载现值）

    /** CN-F3 旧键兼容载体（@ConfigurationProperties 绑 travel.rag.city-attr-key 面保留一版本）。 */
    private String cityAttrKey = "";

    /** BW-10⑨：向量缓存（键 agentic.rag.embedding.*） */
    private final Embedding embedding = new Embedding();

    /** BW-10⑨：tavily 前缀（键 agentic.rag.tavily.credits-key-prefix；空=ns 派生回退） */
    private final Tavily tavily = new Tavily();

    public QueryCache getQueryCache() {
        return queryCache;
    }

    public QueryCoalesce getQueryCoalesce() {
        return queryCoalesce;
    }

    public long getCoalesceJoinTimeoutMs() {
        return coalesceJoinTimeoutMs;
    }

    public void setCoalesceJoinTimeoutMs(long coalesceJoinTimeoutMs) {
        this.coalesceJoinTimeoutMs = coalesceJoinTimeoutMs;
    }

    /** CN-F3 双读桥合并 getter：新键优先，空则回落旧键（一版本后删旧载体+本桥）。 */
    public String getCityAttrKey() {
        return primaryAttrKey != null && !primaryAttrKey.isBlank()
                ? primaryAttrKey : cityAttrKey;
    }

    /** CN-F3：GraphKernel 消费面切换至本 getter（新键优先语义单点）。 */
    public String getPrimaryAttrKey() {
        return getCityAttrKey();
    }

    public void setPrimaryAttrKey(String primaryAttrKey) {
        this.primaryAttrKey = primaryAttrKey;
    }

    public Embedding getEmbedding() {
        return embedding;
    }

    public Tavily getTavily() {
        return tavily;
    }

    public static class QueryCache {
        private boolean enabled = true;
        private long ttlMs = 60_000L;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getTtlMs() {
            return ttlMs;
        }

        public void setTtlMs(long ttlMs) {
            this.ttlMs = ttlMs;
        }
    }

    public static class QueryCoalesce {
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Embedding {
        private int cacheSize = 256;
        private long cacheTtlMs = 86_400_000L;

        public int getCacheSize() {
            return cacheSize;
        }

        public void setCacheSize(int cacheSize) {
            this.cacheSize = cacheSize;
        }

        public long getCacheTtlMs() {
            return cacheTtlMs;
        }

        public void setCacheTtlMs(long cacheTtlMs) {
            this.cacheTtlMs = cacheTtlMs;
        }
    }

    public static class Tavily {
        private String creditsKeyPrefix = "";

        public String getCreditsKeyPrefix() {
            return creditsKeyPrefix;
        }

        public void setCreditsKeyPrefix(String creditsKeyPrefix) {
            this.creditsKeyPrefix = creditsKeyPrefix;
        }
    }

    public WebSearch getWebSearch() {
        return webSearch;
    }

    /**
     * R4（BO-2a）：联网搜索兜底配置镜像——WebSearchProperties（{@code 迁移期旧键*}）
     * 字段逐字迁入（含缺省值/行为方法/ProviderProperties 嵌套，键域 agentic 化）。
     * 桥接绑定链：迁移期旧键* → NamespaceBridge 投影 → agentic.rag.web-search.*
     * → 本嵌套类 relaxed binding（R4 关键行为断言锚定全链值等价）。
     */
    public static class WebSearch {

        /** 总开关（false = Noop 直通，行为等价 Phase 1/2/3） */
        private boolean enabled = false;

        /** 单次搜索超时（SSE 流式路径延迟保护） */
        @Min(1)
        private long timeoutMs = 1500;

        /** 每分钟限频（框架 RateLimiter） */
        private int rateLimitPerMinute = 10;

        /** 日配额（超限熔断至次日；本地内存计数） */
        private int dailyQuota = 100;

        /** BW-10⑫：clientInfo 宿主后缀（默认=原硬编码 -knowledge） */
        /** CK-C5：默认空（框架业务词残留清偿=pingDomain 双面判例复刻）——knowledge yml
         *  显式 agentic.rag.web-search.hostSuffix: -knowledge 承接现值（键面回退=删显式行）。 */
        private String hostSuffix = "";

        public String getHostSuffix() {
            return hostSuffix;
        }

        public void setHostSuffix(String hostSuffix) {
            this.hostSuffix = hostSuffix;
        }

        /** BW-8⑥：MCP 熔断三参（默认=原硬编码 3/60000/30000） */
        @Min(1)
        private int circuitFailureThreshold = 3;
        @Min(1)
        private long circuitWindowMs = 60_000L;
        @Min(1)
        private long circuitOpenMs = 30_000L;

        public int getCircuitFailureThreshold() {
            return circuitFailureThreshold;
        }

        public void setCircuitFailureThreshold(int circuitFailureThreshold) {
            this.circuitFailureThreshold = circuitFailureThreshold;
        }

        public long getCircuitWindowMs() {
            return circuitWindowMs;
        }

        public void setCircuitWindowMs(long circuitWindowMs) {
            this.circuitWindowMs = circuitWindowMs;
        }

        public long getCircuitOpenMs() {
            return circuitOpenMs;
        }

        public void setCircuitOpenMs(long circuitOpenMs) {
            this.circuitOpenMs = circuitOpenMs;
        }

        /** CM-E7：触发补全的字段（缺省空，业务侧配置）。 */
        private java.util.List<String> enrichFields = new java.util.ArrayList<>();

        /** M8-5：回写数据库开关（默认 false，先观测抽取质量再开启） */
        private boolean writebackEnabled = false;

        /** J-2e：月度积分硬限（Tavily 免费 tier 1000/月；达到后完全停止搜索） */
        private int monthlyCreditLimit = 1000;

        /** J-2e：月度预警阈值（80%；达到后暂停 description 批量补全） */
        private int monthlyWarnThreshold = 800;

        /** J-2e：月度降级阈值（50%；达到后只处理高价值景点） */
        private int monthlyDegradeThreshold = 500;

        /** BW-10⑨：额度模式（strict=硬停/advisory=仅告警；非 advisory 值一律落 strict=安全默认） */
        private String quotaMode = "strict";

        public String getQuotaMode() {
            return quotaMode;
        }

        public void setQuotaMode(String quotaMode) {
            this.quotaMode = quotaMode;
        }

        /** M9-2：补全模式（sync=现状同步补全；async=本轮回 null + 后台回写） */
        private String fillMode = "sync";

        /** async 补全模式判断（大小写不敏感） */
        public boolean isAsyncFillMode() {
            return "async".equalsIgnoreCase(fillMode);
        }

        /** M9-2：搜索源注册表（priority 升序；providers 为空时保留 MCP duckduckgo 传统语义） */
        private java.util.List<ProviderProperties> providers = new java.util.ArrayList<>();

        /**
         * 指定源是否在总开关开启时可用。
         * providers 为空 = 传统单源语义（duckduckgo/MCP 受总开关控制）；
         * providers 非空 = 总开关 && 该源 enabled。
         */
        public boolean isProviderEnabled(String name) {
            if (!enabled || name == null || name.isBlank()) {
                return false;
            }
            if (providers == null || providers.isEmpty()) {
                return "duckduckgo".equals(name);
            }
            return providers.stream()
                    .anyMatch(p -> name.equals(p.getName()) && p.isEnabled());
        }

        public java.util.Optional<ProviderProperties> findProvider(String name) {
            if (providers == null || name == null) {
                return java.util.Optional.empty();
            }
            return providers.stream()
                    .filter(p -> name.equals(p.getName()))
                    .findFirst();
        }

        /** enabled 且已排序（priority 升序）的 provider 配置列表 */
        public java.util.List<ProviderProperties> enabledProviders() {
            if (providers == null || providers.isEmpty()) {
                return java.util.List.of();
            }
            return providers.stream()
                    .filter(ProviderProperties::isEnabled)
                    .sorted(java.util.Comparator.comparingInt(p -> Math.max(1, p.getPriority())))
                    .toList();
        }

        /** M9-2：搜索源描述符 */
        public static class ProviderProperties {

            /** tavily / duckduckgo / bocha（预留） */
            private String name = "";

            private boolean enabled = false;

            /** API Key 环境变量名（如 TAVILY_API_KEY；缺失视为禁用并告警） */
            private String apiKeyEnv = "";

            /** M13-1：API Key 直连值（仅允许本地未提交配置；优先于 apiKeyEnv） */
            private String apiKey = "";

            /** HTTP 端点（Tavily/博查直连）；duckduckgo/MCP 可不填 */
            private String baseUrl = "";

            /** 单次请求超时（毫秒；async 模式可放宽到 10s 量级） */
            private long timeoutMs = 10_000L;

            /** 选择顺序（1=primary；升序优先） */
            private int priority = 99;

            public String getName() {
                return name;
            }

            public void setName(String name) {
                this.name = name;
            }

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public String getApiKeyEnv() {
                return apiKeyEnv;
            }

            public void setApiKeyEnv(String apiKeyEnv) {
                this.apiKeyEnv = apiKeyEnv;
            }

            public String getApiKey() {
                return apiKey;
            }

            public void setApiKey(String apiKey) {
                this.apiKey = apiKey;
            }

            public String getBaseUrl() {
                return baseUrl;
            }

            public void setBaseUrl(String baseUrl) {
                this.baseUrl = baseUrl;
            }

            public long getTimeoutMs() {
                return timeoutMs;
            }

            public void setTimeoutMs(long timeoutMs) {
                this.timeoutMs = timeoutMs;
            }

            public int getPriority() {
                return priority;
            }

            public void setPriority(int priority) {
                this.priority = priority;
            }
        }

        /**
         * M8-9b：MCP stdio 启动命令（适配器后台建连使用；失败自动降级不阻断启动）。
         * 默认 Windows 命令（Java ProcessBuilder 无法直接执行 npx.cmd，必须 cmd /c 包装）；
         * Linux/macOS 可覆盖为 ["npx", "-y", "duckduckgo-mcp-server"]。
         */
        private java.util.List<String> mcpCommand =
                new java.util.ArrayList<>();  // CI-D5：默认去业务化=空默认（消费点 adapter 自有空值回退，Windows 形态值=业务 local.example 持有）

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getRateLimitPerMinute() {
            return rateLimitPerMinute;
        }

        public void setRateLimitPerMinute(int rateLimitPerMinute) {
            this.rateLimitPerMinute = rateLimitPerMinute;
        }

        public int getDailyQuota() {
            return dailyQuota;
        }

        public void setDailyQuota(int dailyQuota) {
            this.dailyQuota = dailyQuota;
        }

        public java.util.List<String> getEnrichFields() {
            return enrichFields;
        }

        public void setEnrichFields(java.util.List<String> enrichFields) {
            this.enrichFields = enrichFields;
        }

        public boolean isWritebackEnabled() {
            return writebackEnabled;
        }

        public void setWritebackEnabled(boolean writebackEnabled) {
            this.writebackEnabled = writebackEnabled;
        }

        public int getMonthlyCreditLimit() {
            return monthlyCreditLimit;
        }

        public void setMonthlyCreditLimit(int monthlyCreditLimit) {
            this.monthlyCreditLimit = monthlyCreditLimit;
        }

        public int getMonthlyWarnThreshold() {
            return monthlyWarnThreshold;
        }

        public void setMonthlyWarnThreshold(int monthlyWarnThreshold) {
            this.monthlyWarnThreshold = monthlyWarnThreshold;
        }

        public int getMonthlyDegradeThreshold() {
            return monthlyDegradeThreshold;
        }

        public void setMonthlyDegradeThreshold(int monthlyDegradeThreshold) {
            this.monthlyDegradeThreshold = monthlyDegradeThreshold;
        }

        public String getFillMode() {
            return fillMode;
        }

        public void setFillMode(String fillMode) {
            this.fillMode = fillMode;
        }

        public java.util.List<ProviderProperties> getProviders() {
            return providers;
        }

        public void setProviders(java.util.List<ProviderProperties> providers) {
            this.providers = providers;
        }

        public java.util.List<String> getMcpCommand() {
            return mcpCommand;
        }

        public void setMcpCommand(java.util.List<String> mcpCommand) {
            this.mcpCommand = mcpCommand;
        }
    }
}
