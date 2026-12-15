package com.travel.domain.guard;

/**
 * CK-C1/C2：Nacos 推送→EnvironmentChangeEvent→词表/regex 热重建。仅响应 agentic.guard.*〔生产
 * GuardProperties 绑定前缀，GuardDomainConfig 实锚〕与 travel.chat.word-lists.* 前缀（骨架
 * travel.guard.* 双前缀保留=任一变化即触发）；重建失败=保留旧面+ERROR（fail-safe 不空窗）。
 * 零 @RefreshScope（E-规则）。spring-cloud-context 由 chat-domain pom 显式声明。
 *
 * <p>CL-audit2-B（2026-11-05 审计实弹）：预算限值热更分支。实弹裁决链：Nacos 推
 * {@code travel.ai.budget.*} → 活桥（cl-audit2-A）解析 agentic 孪生键（Refresh keys 列表实证）
 * → 但 ConfigurationPropertiesRebinder 对 {@link com.agentic.framework.gateway.config.AgenticGatewayModelProperties}
 * 的重绑未达守卫（limit=0 六连发零拒绝实锚；root cause 未终钉）——本分支以 guard 词表
 * 同款<b>已实弹验证</b>的显式 Binder 路径重绑预算三值（enabled/daily/hourly；redisEnabled
 * 非热更面维持 CL-A2 原案）至活 bean，LLMBudgetGuard Supplier 逐调用读即取新值。</p>
 */
@org.springframework.stereotype.Component
public class GuardVocabRefreshListener {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GuardVocabRefreshListener.class);

    private final org.springframework.core.env.Environment environment;
    private final java.util.List<com.agentic.framework.core.content.GuardRule> rules;
    private final com.travel.common.config.ChatWordLists wordLists;
    private final com.agentic.framework.gateway.config.AgenticGatewayModelProperties gatewayProperties;
    // CV-H8b①：活 GuardProperties（GuardDomainConfig rules 与 GuardService 共用的同一 bean）+输出扫描 Port
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.GuardProperties> liveProps;
    private final org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.OutputSanitizerPort> sanitizerPort;
    /** CW-E5a + 审计修复：热更时同步刷新 GuardVariantFolder 激活链。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.util.List<com.agentic.framework.core.content.GuardVariantFolder> variantFolders = java.util.List.of();
    /** CY-D5 op5：记忆消毒面热更链（optional 注入，缺位跳过） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agentic.framework.core.content.PatternProvider patternProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.memory.SanitizerPatternsRefresher sanitizerPatternsRefresher;

    public GuardVocabRefreshListener(org.springframework.core.env.Environment environment,
                                     java.util.List<com.agentic.framework.core.content.GuardRule> rules,
                                     org.springframework.beans.factory.ObjectProvider<com.travel.common.config.ChatWordLists> wordLists,
                                     org.springframework.beans.factory.ObjectProvider<com.agentic.framework.gateway.config.AgenticGatewayModelProperties> gatewayProperties,
                                     org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.GuardProperties> liveProps,
                                     org.springframework.beans.factory.ObjectProvider<com.agentic.framework.core.content.OutputSanitizerPort> sanitizerPort) {
        this.environment = environment;
        this.rules = rules;
        this.wordLists = wordLists.getIfAvailable();
        this.gatewayProperties = gatewayProperties.getIfAvailable();
        this.liveProps = liveProps;
        this.sanitizerPort = sanitizerPort;
    }

    @org.springframework.context.event.EventListener
    // CY-D5 op1：最低优先级——保证在配置重绑（ConfigurationPropertiesRebinder）之后执行
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
    public void onChange(org.springframework.cloud.context.environment.EnvironmentChangeEvent event) {
        boolean guard = event.getKeys().stream().anyMatch(k ->
                k.startsWith(com.agentic.framework.core.content.GuardProperties.PREFIX + ".") || k.startsWith("travel.guard."));
        boolean words = event.getKeys().stream().anyMatch(k -> k.startsWith("travel.chat.word-lists."));
        boolean budget = event.getKeys().stream().anyMatch(k ->
                k.startsWith(com.agentic.framework.gateway.config.AgenticGatewayModelProperties.PREFIX + ".budget.") || k.startsWith("travel.ai.budget."));
        if (guard) {
            try {
                com.agentic.framework.core.content.GuardProperties fresh = org.springframework.boot.context.properties.bind.Binder
                        .get(environment).bind(com.agentic.framework.core.content.GuardProperties.PREFIX,
                                com.agentic.framework.core.content.GuardProperties.class)
                        .orElseThrow(() -> new IllegalStateException(com.agentic.framework.core.content.GuardProperties.PREFIX + " 绑定为空"));
                // CM-A3 两阶段：第一阶段全规则校验+编译（零交换暂存）；任一失败→零更新保留旧面
                // （旧单 try 逐规则交换=第 N 规则失败时前 N-1 已落地=半更新面，本改造升级为零更新 fail-safe）
                java.util.List<Runnable> staged = new java.util.ArrayList<>();
                try {
                    for (com.agentic.framework.core.content.GuardRule r : rules) {
                        if (r instanceof StagedReload s) {
                            Runnable swap = s.stageReload(fresh);
                            if (swap != null) {
                                staged.add(swap);
                            }
                        } else {
                            r.reload(fresh); // 无词面状态规则（默认空 reload）维持旧径
                        }
                    }
                } catch (RuntimeException e) {
                    // CY-D5 op4（L-8）：折叠链已先行换新——stageReload 失败先还原旧链再退出（零更新语义不变）
                    GuardDomainConfig.applyVariantFolders(liveProps.getIfAvailable(), variantFolders);
                    log.warn("[GuardVocabRefresh] 两阶段构建失败，零更新保留旧面（暂存全部丢弃）rules={}",
                            rules.size(), e);
                    return;
                }
                // CY-D5 op4（L-8）：折叠链先行——先换折叠链再交换新词面，两侧对称
                GuardDomainConfig.applyVariantFolders(fresh, variantFolders);
                staged.forEach(Runnable::run); // 第二阶段：逐规则 volatile 交换（构建已全成功）
                // CV-H8b①：守卫开关热更（四布尔直拷+输出扫描族开关；同一 try 内=词面已换后同步生效）
                com.agentic.framework.core.content.GuardProperties live = liveProps.getIfAvailable();
                if (live != null) {
                    live.applySwitchesFrom(fresh);
                    // 2026-12-07 实弹修正：词族也要拷进常驻 bean——输出扫描 Sanitizer 持有的是常驻 bean 并逐调用读词族，
                    // 只拷开关时词表热更后输入守卫已生效、输出面仍用启动时的词表（直到重启）。
                    com.agentic.framework.core.content.GuardProperties.VocabFamilies lv = live.getVocabFamilies();
                    com.agentic.framework.core.content.GuardProperties.VocabFamilies fv = fresh.getVocabFamilies();
                    lv.setEnabled(fv.isEnabled());
                    lv.setMultilingualWarn(fv.getMultilingualWarn());
                    lv.setDelimiterTemplateWarn(fv.getDelimiterTemplateWarn());
                    lv.setIndirectTriggerBlock(fv.getIndirectTriggerBlock());
                    lv.setExfiltrationBlock(fv.getExfiltrationBlock());
                    lv.setFamilyPairs(fv.getFamilyPairs());
                    // CY-D5 op2：注入词族/毒性族同步拷贝——输出面 Sanitizer 持常驻 bean 逐调用读，
                    // 只拷开关与 vocab-families 时 prompt-injection/toxicity 词族仍用启动词表（直到重启）
                    if (live.getPromptInjection() != null && fresh.getPromptInjection() != null) {
                        live.getPromptInjection().setBlockKeywords(fresh.getPromptInjection().getBlockKeywords());
                        live.getPromptInjection().setWarnKeywords(fresh.getPromptInjection().getWarnKeywords());
                        live.getPromptInjection().setRoleLinePrefixes(fresh.getPromptInjection().getRoleLinePrefixes());
                    }
                    if (live.getToxicity() != null && fresh.getToxicity() != null
                            && live.getToxicity().getFamilies() != null
                            && fresh.getToxicity().getFamilies() != null) {
                        live.getToxicity().getFamilies().clear();
                        live.getToxicity().getFamilies().putAll(fresh.getToxicity().getFamilies());
                    }
                }
                // CV 审计修复（H8b① 规格缺陷）：两类各读自身的构造键——
                // obfuscation-decode 规则 ← travel.guard.obfuscation-decode.enabled，
                // 输出扫描 Sanitizer ← travel.guard.output-scan.enabled。
                // （原实现把 output-scan 一个键同时喂两类：两键取值不同的环境里，一次词表热更
                //   就会把另一类守卫翻转成另一键的取值=潜在静默降级/越权升级。）
                boolean obfuscationDecode = environment.getProperty(
                        "travel.guard.obfuscation-decode.enabled", Boolean.class, false);
                for (com.agentic.framework.core.content.GuardRule r : rules) {
                    if (r instanceof com.travel.domain.guard.ObfuscationDecodeRule odr) {
                        odr.setEnabled(obfuscationDecode);
                    }
                }
                boolean outputScan = environment.getProperty("travel.guard.output-scan.enabled", Boolean.class, true);   // 缺省与 GuardDomainConfig 同值（原 false=一次热更就把消毒器翻回去）
                if (sanitizerPort.getIfAvailable()
                        instanceof com.travel.domain.guard.sanitizer.VocabFamilyOutputSanitizer vfos) {
                    vfos.setEnabled(outputScan);
                }
                // CY-D5 op5：记忆消毒面热更——注入词族重建（fresh 词表 join 原文面）+活词面刷新（缺位跳过）
                if (patternProvider != null && fresh.getPromptInjection() != null) {
                    java.util.List<String> bk = fresh.getPromptInjection().getBlockKeywords();
                    java.util.List<String> wk = fresh.getPromptInjection().getWarnKeywords();
                    java.util.List<String> rp = fresh.getPromptInjection().getRoleLinePrefixes();
                    patternProvider.rebuild(bk == null ? "" : String.join(",", bk),
                            wk == null ? "" : String.join(",", wk),
                            rp == null ? "" : String.join(",", rp));
                }
                if (sanitizerPatternsRefresher != null) {
                    sanitizerPatternsRefresher.refresh();
                }
                log.info("[GuardVocabRefresh] guard 词表热重建完成 rules={}", rules.size());
            } catch (RuntimeException e) {
                log.error("[GuardVocabRefresh] guard 词表重建失败，保留旧面", e);
            }
        }
        if (budget && gatewayProperties != null) {
            try {
                com.agentic.framework.gateway.config.AgenticGatewayModelProperties.Budget fresh =
                        org.springframework.boot.context.properties.bind.Binder
                                .get(environment).bind(com.agentic.framework.gateway.config.AgenticGatewayModelProperties.PREFIX + ".budget",
                                        com.agentic.framework.gateway.config.AgenticGatewayModelProperties.Budget.class)
                                .orElseThrow(() -> new IllegalStateException(
                                        com.agentic.framework.gateway.config.AgenticGatewayModelProperties.PREFIX + ".budget 绑定为空"));
                com.agentic.framework.gateway.config.AgenticGatewayModelProperties.Budget live =
                        gatewayProperties.getBudget();
                live.setEnabled(fresh.isEnabled());
                live.setDailyTokens(fresh.getDailyTokens());
                live.setHourlyTokens(fresh.getHourlyTokens());
                log.info("[GuardVocabRefresh] 预算限值热更完成 enabled={} daily={} hourly={}",
                        fresh.isEnabled(), fresh.getDailyTokens(), fresh.getHourlyTokens());
            } catch (RuntimeException e) {
                log.error("[GuardVocabRefresh] 预算限值热更失败，保留旧面", e);
            }
        }
        if (words && wordLists != null) {
            try {
                wordLists.recompileRegex(); // C2：volatile Pattern 交换；校验失败抛出→保留旧面
                log.info("[GuardVocabRefresh] word-lists regex 热重编译完成");
            } catch (RuntimeException e) {
                log.error("[GuardVocabRefresh] word-lists 重编译失败，保留旧面", e);
            }
        }
    }

    /** CM-A3：两阶段热更协议（业务侧规则实现；stage=校验+编译零交换，返回 null=本规则无面可换，
     *  抛出=校验失败触发监听器全量零更新；返回闭包=第二阶段唯一落地面）。 */
    interface StagedReload {
        java.lang.Runnable stageReload(com.agentic.framework.core.content.GuardProperties props);
    }
}
