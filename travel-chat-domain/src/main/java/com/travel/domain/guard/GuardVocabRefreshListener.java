package com.travel.domain.guard;

/**
 * CK-C1/C2：Nacos 推送→EnvironmentChangeEvent→词表/regex 热重建。仅响应 agentic.guard.*〔生产
 * GuardProperties 绑定前缀，GuardDomainConfig 实锚〕与 travel.chat.word-lists.* 前缀（骨架
 * travel.guard.* 双前缀保留=任一变化即触发）；重建失败=保留旧面+ERROR（fail-safe 不空窗）。
 * 零 @RefreshScope（E-规则）。spring-cloud-context 由 chat-domain pom 显式声明。
 */
@org.springframework.stereotype.Component
public class GuardVocabRefreshListener {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(GuardVocabRefreshListener.class);

    private final org.springframework.core.env.Environment environment;
    private final java.util.List<com.agentic.framework.core.content.GuardRule> rules;
    private final com.travel.common.config.ChatWordLists wordLists;

    public GuardVocabRefreshListener(org.springframework.core.env.Environment environment,
                                     java.util.List<com.agentic.framework.core.content.GuardRule> rules,
                                     org.springframework.beans.factory.ObjectProvider<com.travel.common.config.ChatWordLists> wordLists) {
        this.environment = environment;
        this.rules = rules;
        this.wordLists = wordLists.getIfAvailable();
    }

    @org.springframework.context.event.EventListener
    public void onChange(org.springframework.cloud.context.environment.EnvironmentChangeEvent event) {
        boolean guard = event.getKeys().stream().anyMatch(k ->
                k.startsWith("agentic.guard.") || k.startsWith("travel.guard."));
        boolean words = event.getKeys().stream().anyMatch(k -> k.startsWith("travel.chat.word-lists."));
        if (guard) {
            try {
                com.agentic.framework.core.content.GuardProperties fresh = org.springframework.boot.context.properties.bind.Binder
                        .get(environment).bind("agentic.guard", com.agentic.framework.core.content.GuardProperties.class)
                        .orElseThrow(() -> new IllegalStateException("agentic.guard 绑定为空"));
                for (com.agentic.framework.core.content.GuardRule r : rules) {
                    r.reload(fresh); // PIR/TR 覆盖=volatile 词面交换
                }
                log.info("[GuardVocabRefresh] guard 词表热重建完成 rules={}", rules.size());
            } catch (RuntimeException e) {
                log.error("[GuardVocabRefresh] guard 词表重建失败，保留旧面", e);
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
}
