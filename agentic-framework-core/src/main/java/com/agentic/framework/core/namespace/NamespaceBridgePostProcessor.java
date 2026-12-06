package com.agentic.framework.core.namespace;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.util.StringUtils;

import com.agentic.framework.core.AgenticNamespace;

/**
 * E-97 命名空间桥接器（BL-1a）。
 *
 * <p><b>R5/P0㉒ 形态铁律</b>：实现 {@link BeanDefinitionRegistryPostProcessor} + {@link PriorityOrdered}
 * + {@link Ordered#HIGHEST_PRECEDENCE}——注册通道=spring.factories ApplicationContextInitializer
 * （{@link NamespaceBridgeInitializer} → {@code context.addBeanFactoryPostProcessor}），使本类在
 * ConfigurationClassPostProcessor（@Conditional 求值者）之前执行；AutoConfiguration.imports @Bean
 * 形态的 BDRPP 定义需 CCPP 处理后才可被发现，必然晚于条件求值（R5 两段式否决），禁用该通道。</p>
 *
 * <p>职责：①推导 ns 并落盘 NamespacePropertySource（R8：键 {@code agentic.namespace}，显式配置存在时不覆盖）；
 * ②把 env 中 {@code ns.*} 旧键投影为 {@code agentic.*}（仅 agentic.* 未显式设置时）——
 * 框架自此单读 {@code ${agentic.x:默认}}，旧 travel.* yml 键零触碰即续命（E-97 桥接式单读）。</p>
 */
public class NamespaceBridgePostProcessor implements BeanDefinitionRegistryPostProcessor, PriorityOrdered {

    private static final Logger log = LoggerFactory.getLogger(NamespaceBridgePostProcessor.class);

    /** 桥接投影 PropertySource 名（最高优先源之后插入，显式配置仍优先于投影值） */
    public static final String PROPERTY_SOURCE_NAME = "agenticNamespaceBridge";

    /** BL-11b：投影键数预算阈值（BL-10 挂账；超限 warn 不阻断，公开预算面可断言）。
     * CA-4e：计数口径排除数组索引键（R3-1——投影面零变化）。
     * CV-H1⑥：默认值保留 384（现值等价），实例阈值可经 agentic.namespace.projection-warn-threshold 覆盖。 */
    public static final int PROJECTION_WARN_THRESHOLD_DEFAULT = 384; // CP-D3②：256→384

    /** CV-H1⑥：实例阈值（ctor 自 env 读；缺省=常量默认）。 */
    private final int projectionWarnThreshold;

    /** CV-H1⑥：键重写外置映射（agentic.namespace.key-rewrites，默认空=零重写；etl 三映射=业务 yml 回填）。 */
    /** static=静态内层类 rewriteTarget 调用面共享（BFPP 单实例生命周期=等价）； */
    private static final java.util.Map<String, String> keyRewrites = new java.util.HashMap<>();

    /** CA-4e：数组索引键形态（yml 列表展开投影键，如 models[0].name）。 */
    private static final java.util.regex.Pattern ARRAY_INDEX_KEY_PATTERN =
            java.util.regex.Pattern.compile("\\[\\d+\\]");

    private final ConfigurableEnvironment environment;

    public NamespaceBridgePostProcessor(ConfigurableEnvironment environment) {
        this.projectionWarnThreshold = environment.getProperty(
                "agentic.namespace.projection-warn-threshold", Integer.class,
                PROJECTION_WARN_THRESHOLD_DEFAULT);
        String rw = environment.getProperty("agentic.namespace.key-rewrites", "");
        // CV-H1⑥：逗号形态 source=target 对（禁 yaml 嵌套=BFPP 环境读取面标量兼容）
        for (String pair : rw.split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank() && !kv[1].isBlank()) {
                keyRewrites.put(kv[0].trim(), kv[1].trim());
            }
        }
        this.environment = environment;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        MutablePropertySources sources = environment.getPropertySources();
        if (sources.contains(PROPERTY_SOURCE_NAME)) {
            return;
        }
        String explicit = environment.getProperty(AgenticNamespace.NAMESPACE_KEY);
        boolean hasExplicit = StringUtils.hasText(explicit);
        String ns = hasExplicit ? AgenticNamespace.sanitize(explicit) : deriveNamespace(registry);
        if (ns == null) {
            ns = AgenticNamespace.APP_FALLBACK;
        }

        Map<String, String> origins = new LinkedHashMap<>();
        Map<String, Object> fixedOverrides = new LinkedHashMap<>();
        if (!hasExplicit) {
            fixedOverrides.put(AgenticNamespace.NAMESPACE_KEY, ns);
            fixedOverrides.put(AgenticNamespace.DERIVED_KEY, "true"); // CX-H2：派生只读标记
        } else {
            fixedOverrides.put(AgenticNamespace.DERIVED_KEY, "false");
        }
        String legacyPrefix = ns + ".";
        for (PropertySource<?> source : sources) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String key : enumerable.getPropertyNames()) {
                    if (!key.startsWith(legacyPrefix)) {
                        continue;
                    }
                    String target = rewriteTarget("agentic." + key.substring(legacyPrefix.length()));
                    if (origins.containsKey(target) || environment.getProperty(target) != null) {
                        continue;
                    }
                    Object value = source.getProperty(key);
                    if (value != null) {
                        origins.put(target, key);
                    }
                }
            }
        }
        // BL-11b：投影键数预算（超阈值告警=yml 键域异常膨胀信号，不阻断）。
        // CA-4e/R3-1 P0 翻转：仅 WARN 计数口径排除数组索引键——yml 列表展开的
        // [0..n] 投影键=合法绑定面（模型注册表列表恰靠其完成绑定，过滤投影=启动灾难）；
        // 投影行为零变化（影子键仍投影仍可绑定），计数剔除数组索引形态以恢复预算
        // 语义（修正后 ~200）。
        int projected = origins.size() + fixedOverrides.size();
        long counted = origins.keySet().stream()
                .filter(key -> !ARRAY_INDEX_KEY_PATTERN.matcher(key).find())
                .count();
        if (counted > projectionWarnThreshold) {
            log.warn("[AgenticNamespace] 桥接投影键数 {}（数组索引键 {} 不计）超预算阈值 {}，请核查键域膨胀来源",
                    counted, projected - counted, projectionWarnThreshold);
        }
        if (!origins.isEmpty() || !fixedOverrides.isEmpty()) {
            PropertySource<String> bridgeSource =
                    new LiveBridgePropertySource(PROPERTY_SOURCE_NAME, environment, legacyPrefix, origins, fixedOverrides);
            Iterator<PropertySource<?>> iterator = sources.iterator();
            if (!iterator.hasNext()) {
                sources.addFirst(bridgeSource);
            } else {
                sources.addAfter(iterator.next().getName(), bridgeSource);
            }
        }
        // CB-4c：INFO 拆分计数口径（总数 vs 计数口径=总-数组索引影子）——373 误导消解
        // （WARN 面已 CA-4e 同口径，观测行对齐防误读键域膨胀）
        log.info("[AgenticNamespace] 桥接生效: ns={} (explicit={}), 投影 {} 个键（计数口径 {} + 数组索引影子 {}）({}* -> agentic.*; CL-audit2 动态源)",
                ns, hasExplicit, projected, counted, projected - counted, legacyPrefix);
    }

    /**
     * CL-audit2（2026-11-05 审计实弹修复）：动态桥接源。
     *
     * <p><b>缺陷根因（A2/guard 词表 Nacos 推送实弹双证）</b>：原 {@link MapPropertySource}
     * 启动期一次性快照——Nacos 推送更新的是 travel.* 源，桥内 agentic.* 影子键仍持启动旧值，
     * 且本源居于第二高位（压过 Nacos 源），ConfigurationPropertiesRebinder 重绑读到的仍是旧值
     * =一切经桥键的运行时热更盲区（预算限值/词表全中）。GuardVocabRefreshListener 的显式
     * Binder 重绑同样从本源读旧值（CK-C1 仅合成事件验证、从未 Nacos 实弹——同族盲区）。</p>
     *
     * <p><b>形态</b>：值实时解析（{@code getProperty(agentic.X) → env.getProperty(legacyX)} 现值）；
     * 枚举=启动键集 ∪ 实时扫描 legacy 键（新推送键可发现）；ns 回退键固定（ns 本身不支持热更，
     * 判定面属启动语义）；"显式 agentic 优先"在实时扫描中以排除自源方式判定（启动期在源加入前
     * 判定，等价）。环境未变时逐键解析=启动快照值，行为零漂移（等价律）。</p>
     */
    static final class LiveBridgePropertySource extends EnumerablePropertySource<String> {

        private final ConfigurableEnvironment liveEnv;
        private final String legacyPrefix;
        private final Map<String, String> origins;
        private final Map<String, Object> fixedOverrides;

        LiveBridgePropertySource(String name, ConfigurableEnvironment env, String legacyPrefix,
                                 Map<String, String> origins, Map<String, Object> fixedOverrides) {
            // 自环护栏②（SecondBusinessIsolationTest StackOverflow 实锚）：getSource() 禁止暴露
            // ConfigurableEnvironment——Spring Boot 适配器会展开"source 为环境"的源成其内部源列表
            // （含本源=自展开死循环）。env 走私有字段，source 对象=中性标记。
            super(name, "live-bridge");
            this.liveEnv = env;
            this.legacyPrefix = legacyPrefix;
            this.origins = origins;
            this.fixedOverrides = fixedOverrides;
        }

        @Override
        public Object getProperty(String name) {
            if (fixedOverrides.containsKey(name)) {
                return fixedOverrides.get(name);
            }
            String legacy = origins.get(name);
            if (legacy != null) {
                return liveEnv.getProperty(legacy);
            }
            // 启动后新推送的 legacy 键（未入 origin 表）：identity 反推单键解析。
            // 排他律（老测试 rewrites/strips 两例锁定）：仅当该目标无重写规则
            // （rewriteTarget(name)==name）时 identity 映射才是合法投影路径——
            // 否则未重写旧段位（agentic.llm.*/agentic.rag.rag.*）不得经反推复活。
            if (!name.startsWith("agentic.") || name.length() <= "agentic.".length()
                    || !rewriteTarget(name).equals(name)) {
                return null;
            }
            if (explicitAgenticPresent(name)) {
                return null; // 启动语义等价：任一源显式 agentic.* 优先，本源不影子
            }
            return liveEnv.getProperty(legacyPrefix + name.substring("agentic.".length()));
        }

        @Override
        public String[] getPropertyNames() {
            Map<String, Boolean> targets = new LinkedHashMap<>();
            for (String t : origins.keySet()) {
                targets.put(t, Boolean.FALSE);
            }
            for (PropertySource<?> source : liveEnv.getPropertySources()) {
                if (isSelfOrAttached(source)) {
                    continue;
                }
                if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                    continue;
                }
                for (String key : enumerable.getPropertyNames()) {
                    if (!key.startsWith(legacyPrefix)) {
                        continue;
                    }
                    String target = rewriteTarget("agentic." + key.substring(legacyPrefix.length()));
                    targets.putIfAbsent(target, Boolean.FALSE);
                }
            }
            // 显式 agentic.* 优先：枚举面剔除任何"自源之外存在显式值"的目标键
            // （启动期等价逻辑的运行时形态；自源已排除，不产生自引用误判）。
            targets.entrySet().removeIf(e -> !fixedOverrides.containsKey(e.getKey())
                    && explicitAgenticPresent(e.getKey()));
            return targets.keySet().toArray(new String[0]);
        }

        /**
         * 自环护栏（boot 实弹 StackOverflow 实锚）：env 首位的 {@code configurationProperties}
         * 附加源会把含本源在内的全部源再适配一层——本源枚举/取值再遍历它=互相递归爆栈。
         * 本源两类遍历（实时扫描/显式检查）必须跳过自源与该附加源。
         */
        private boolean isSelfOrAttached(PropertySource<?> source) {
            return source.getName().equals(getName())
                    || "configurationProperties".equals(source.getName());
        }

        private boolean explicitAgenticPresent(String target) {
            for (PropertySource<?> source : liveEnv.getPropertySources()) {
                if (isSelfOrAttached(source)) {
                    continue;
                }
                if (source.getProperty(target) != null) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * BL-2 键段迁移重写表（仅 agentic 目标键的段位对齐，值不改动）：
     * {@code agentic.llm.*} → {@code agentic.memory.llm.*}（LlmGovernor 键域归位 memory 模块段）；
     * {@code agentic.rag.rag.*} → {@code agentic.rag.*}（BK 畸形双 rag 修正的桥接域对齐——
     * 历史环境若存双 rag 旧键，投影时剥离，单读新键 {@code agentic.rag.*} 承接）；
     * {@code agentic.chat.stream.*} → {@code agentic.stream.*}（stream 键域归位剥 chat 段，
     * 与 AgenticStreamProperties 绑定前缀对齐——BL-2b 换注入配套）；
     * BO-2b 三条精确键规则（E-103① 异名对桥接补全——镜像字段名带 scan- 前缀，通用前缀投影
     * 达不到镜像键，逐键重写承接 legacy 运维侧键值）：{@code agentic.etl.change-scan.enabled}
     * → {@code agentic.etl.scan-enabled}、{@code agentic.etl.change-scan.batch-size}
     * → {@code agentic.etl.scan-batch-size}、{@code agentic.etl.change-scan.interval-ms}
     * → {@code agentic.etl.scan-interval-ms}（R6 语义映射表 batch-size↔scanBatchSize 异名对）。
     */
    private static String rewriteTarget(String target) {
        // CQ-A1 复权（2026-11-18，E-179）：CN-I1 退役时"LIVE-KEY=0"核查口径查的是投影目标键，
        // 源键 travel.etl.change-scan.* 在 local yml 与 Nacos 快照始终在场；identity-only 使
        // agentic.etl.scan-enabled 永不绑定 → EtlChangeScanService 兜底对账停摆。
        // 三精确键重写复权；源键双面清零后按 E-179 三验再退役。
        // CV-H1⑥：重写映射外置（agentic.namespace.key-rewrites=业务 yml 回填 etl 三对；默认空=恒等）
        return keyRewrites.getOrDefault(target, target);
    }

    /**
     * E-96 三态之二/三：主类包名第二段（getBeanNamesForAnnotation(SpringBootApplication) 实锚，
     * 多宿主/无宿主/探测异常均回落）> spring.application.name 去尾段 > app（调用方兜底）。
     */
    private String deriveNamespace(BeanDefinitionRegistry registry) {
        if (registry instanceof ConfigurableListableBeanFactory beanFactory) {
            try {
                String[] mainBeans = beanFactory.getBeanNamesForAnnotation(SpringBootApplication.class);
                if (mainBeans.length == 1) {
                    BeanDefinition definition = beanFactory.getBeanDefinition(mainBeans[0]);
                    String className = definition.getBeanClassName();
                    if (className != null && className.lastIndexOf('.') > 0) {
                        String pkg = className.substring(0, className.lastIndexOf('.'));
                        String ns = AgenticNamespace.fromMainClassPackage(pkg);
                        if (ns != null) {
                            return ns;
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("[AgenticNamespace] 主类探测回落: {}", ex.getMessage());
            }
        }
        return AgenticNamespace.fromApplicationName(environment.getProperty("spring.application.name"));
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        // 桥接工作全部在注册表期完成；BDRPP 双回调中本回调为空实现
    }
}
