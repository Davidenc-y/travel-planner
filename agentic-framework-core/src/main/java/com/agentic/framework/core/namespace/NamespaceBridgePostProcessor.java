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
     * CA-4e：计数口径排除数组索引键（R3-1——投影面零变化）。 */
    public static final int PROJECTION_WARN_THRESHOLD = 256;

    /** CA-4e：数组索引键形态（yml 列表展开投影键，如 models[0].name）。 */
    private static final java.util.regex.Pattern ARRAY_INDEX_KEY_PATTERN =
            java.util.regex.Pattern.compile("\\[\\d+\\]");

    private final ConfigurableEnvironment environment;

    public NamespaceBridgePostProcessor(ConfigurableEnvironment environment) {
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

        Map<String, Object> bridged = new LinkedHashMap<>();
        if (!hasExplicit) {
            bridged.put(AgenticNamespace.NAMESPACE_KEY, ns);
        }
        String legacyPrefix = ns + ".";
        for (PropertySource<?> source : sources) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String key : enumerable.getPropertyNames()) {
                    if (!key.startsWith(legacyPrefix)) {
                        continue;
                    }
                    String target = rewriteTarget("agentic." + key.substring(legacyPrefix.length()));
                    if (bridged.containsKey(target) || environment.getProperty(target) != null) {
                        continue;
                    }
                    Object value = source.getProperty(key);
                    if (value != null) {
                        bridged.put(target, value);
                    }
                }
            }
        }
        // BL-11b：投影键数预算（超阈值告警=yml 键域异常膨胀信号，不阻断）。
        // CA-4e/R3-1 P0 翻转：仅 WARN 计数口径排除数组索引键——yml 列表展开的
        // [0..n] 投影键=合法绑定面（模型注册表列表恰靠其完成绑定，过滤投影=启动灾难）；
        // 投影行为零变化（影子键仍投影仍可绑定），计数剔除数组索引形态以恢复预算
        // 语义（修正后 ~200）。
        long counted = bridged.keySet().stream()
                .filter(key -> !ARRAY_INDEX_KEY_PATTERN.matcher(key).find())
                .count();
        if (counted > PROJECTION_WARN_THRESHOLD) {
            log.warn("[AgenticNamespace] 桥接投影键数 {}（数组索引键 {} 不计）超预算阈值 {}，请核查键域膨胀来源",
                    counted, bridged.size() - counted, PROJECTION_WARN_THRESHOLD);
        }
        if (!bridged.isEmpty()) {
            MapPropertySource bridgeSource = new MapPropertySource(PROPERTY_SOURCE_NAME, bridged);
            Iterator<PropertySource<?>> iterator = sources.iterator();
            if (!iterator.hasNext()) {
                sources.addFirst(bridgeSource);
            } else {
                sources.addAfter(iterator.next().getName(), bridgeSource);
            }
        }
        // CB-4c：INFO 拆分计数口径（总数 vs 计数口径=总-数组索引影子）——373 误导消解
        // （WARN 面已 CA-4e/R3-1 同口径，观测行对齐防误读键域膨胀）
        log.info("[AgenticNamespace] 桥接生效: ns={} (explicit={}), 投影 {} 个键（计数口径 {} + 数组索引影子 {}）({}* -> agentic.*)",
                ns, hasExplicit, bridged.size(), counted, bridged.size() - counted, legacyPrefix);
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
    private String rewriteTarget(String target) {
        if (target.startsWith("agentic.llm.")) {
            return "agentic.memory." + target.substring("agentic.".length());
        }
        if (target.startsWith("agentic.rag.rag.")) {
            return "agentic.rag." + target.substring("agentic.rag.rag.".length());
        }
        if (target.startsWith("agentic.chat.stream.")) {
            return "agentic.stream." + target.substring("agentic.chat.stream.".length());
        }
        if (target.equals("agentic.etl.change-scan.enabled")) {
            return "agentic.etl.scan-enabled";
        }
        if (target.equals("agentic.etl.change-scan.batch-size")) {
            return "agentic.etl.scan-batch-size";
        }
        if (target.equals("agentic.etl.change-scan.interval-ms")) {
            return "agentic.etl.scan-interval-ms";
        }
        return target;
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
