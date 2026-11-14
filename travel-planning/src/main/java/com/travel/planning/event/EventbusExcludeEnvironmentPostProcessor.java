package com.travel.planning.event;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.MapPropertySource;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * CN-E1（E-172 立法载体）：RabbitAutoConfiguration exclude 单源化 EnvironmentPostProcessor。
 *
 * <p><b>E-172 铁律</b>：{@code spring.autoconfigure.exclude} 中的 RabbitAutoConfiguration
 * **只允许由本 EPP 按 eventbus 三键派生注入**，禁止任何手写静态 exclude 复发（CB 断 boot
 * 判例固化：type=rabbit 时静态 exclude 仍在=ConnectionFactory 缺=启动即断）。</p>
 *
 * <p><b>rabbitNeeded 单一判定函数</b>（复审修正 2026-11-11，防 E1/E6 互锁断 boot）：
 * {@code mode ∈ {rabbit, dual} || consume-from == rabbit || type == rabbit}——三键任一
 * 要求 Rabbit 即**不注入** exclude（Rabbit 自动装配可用）；三键全缺省=redis 语义→
 * 注入 exclude（幂等：已有项不重复加）。</p>
 *
 * <p>Order=Ordered.LOWEST_PRECEDENCE（晚于 Nacos config data 加载——ChatDomainConfig
 * EPP 先例同位）。注册=travel-planning META-INF/spring.factories（Boot 3 EPP 仍走
 * spring.factories，ChatDomainConfig 先例）。</p>
 */
public class EventbusExcludeEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String EXCLUDE_KEY = "spring.autoconfigure.exclude";

    static final String RABBIT_EXCLUDE =
            "org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment,
                                       SpringApplication application) {
        MutablePropertySources sources = environment.getPropertySources();
        String mode = environment.getProperty("travel.eventbus.mode");
        String consumeFrom = environment.getProperty("travel.eventbus.consume-from");
        String type = environment.getProperty("travel.eventbus.type");
        if (rabbitNeeded(mode, consumeFrom, type)) {
            logNeeded(mode, consumeFrom, type);
            return; // 三键任一要求 Rabbit=不注入 exclude（Rabbit 自动装配可用）
        }
        // 全缺省=redis 语义→注入 exclude（幂等：既有项集合去重）
        Set<String> existing = new HashSet<>();
        String current = environment.getProperty(EXCLUDE_KEY);
        if (current != null && !current.isBlank()) {
            existing.addAll(Arrays.asList(current.split("\\s*,\\s*")));
        }
        if (existing.contains(RABBIT_EXCLUDE)) {
            return; // 幂等：已注入过（Nacos/yml 残留面不重复追加）
        }
        existing.add(RABBIT_EXCLUDE);
        String joined = String.join(",", existing);
        // 写入首位高优先 property source（Boot exclude 键默认无来源时以本 source 承载；
        // 既有来源键存在时 addFirst 覆盖生效——exclude 列表语义=合并去重值等价）
        String sourceName = "cnE1EventbusExclude";
        if (sources.contains(sourceName)) {
            sources.replace(sourceName, new MapPropertySource(sourceName, Map.of(EXCLUDE_KEY, joined)));
        } else {
            sources.addFirst(new MapPropertySource(sourceName, Map.of(EXCLUDE_KEY, joined)));
        }
    }

    /**
     * rabbitNeeded 单一判定函数（E-172 单源；复审修正防 E1/E6 互锁断 boot）：
     * mode ∈ {rabbit, dual} || consume-from == rabbit || type == rabbit。
     */
    static boolean rabbitNeeded(String mode, String consumeFrom, String type) {
        return "rabbit".equals(mode) || "dual".equals(mode)
                || "rabbit".equals(consumeFrom)
                || "rabbit".equals(type);
    }

    private static void logNeeded(String mode, String consumeFrom, String type) {
        // 静态面禁 slf4j（EPP 早于日志装配）——System.out 单行留档（启动日志可见面）
        System.out.println("[EventbusExcludeEPP] rabbitNeeded=true (mode=" + mode
                + ", consume-from=" + consumeFrom + ", type=" + type
                + ") —— 不注入 RabbitAutoConfiguration exclude");
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
