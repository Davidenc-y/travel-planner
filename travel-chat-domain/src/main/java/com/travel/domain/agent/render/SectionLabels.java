package com.travel.domain.agent.render;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CL-C4 / CW-K3：节标签 yml 单源承载（改为 Spring {@code @Component} 持有 {@link SectionLabelsProperties}，
 * 支持 Environment / Nacos 覆盖；无 Spring 容器的纯单测路径保留 classpath lazy 兜底）。
 */
@Component
public class SectionLabels {

    private static volatile Map<String, String> labels;

    private final SectionLabelsProperties properties;

    public SectionLabels(SectionLabelsProperties properties) {
        this.properties = properties;
        if (properties != null && properties.getSectionLabels() != null && !properties.getSectionLabels().isEmpty()) {
            Map<String, String> merged = new LinkedHashMap<>(loadFromClasspath());
            merged.putAll(properties.getSectionLabels());
            labels = Map.copyOf(merged);
        }
    }

    /** 包级测试清理口，防止单测构造覆盖污染同 JVM 后续测试静态缓存。 */
    static void resetCache() {
        labels = null;
    }

    /** Bean 实例读取入口（优先取 properties 绑定值，缺省回退静态单源）。 */
    public String getLabel(String key) {
        if (properties != null && properties.getSectionLabels() != null) {
            String bound = properties.getSectionLabels().get(key);
            if (bound != null) {
                return bound;
            }
        }
        return get(key);
    }

    /** 静态兼容读取入口（缺键=ISE；Environment 覆盖值通过构造注入同步至此）。 */
    public static String get(String key) {
        Map<String, String> m = labels;
        if (m == null) {
            m = loadFromClasspath();
            labels = m;
        }
        String v = m.get(key);
        if (v == null) {
            throw new IllegalStateException("travel.chat.response.section-labels 缺键: " + key
                    + "（yml 单源 fail-fast，禁字面回退）");
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> loadFromClasspath() {
        try (InputStream in = SectionLabels.class.getClassLoader()
                .getResourceAsStream("application-chat.yml")) {
            if (in == null) {
                throw new IllegalStateException(
                        "application-chat.yml 不在类路径（SectionLabels 装载失败，E-148 fail-fast）");
            }
            Map<String, Object> root = new Yaml().load(in);
            Map<String, Object> travel = (Map<String, Object>) root.get("travel");
            Map<String, Object> chat = (Map<String, Object>) travel.get("chat");
            Map<String, Object> response = (Map<String, Object>) chat.get("response");
            if (response == null) {
                throw new IllegalStateException(
                        "travel.chat.response 块缺失（SectionLabels 装载失败，E-148 fail-fast）");
            }
            Map<String, String> sectionLabels = (Map<String, String>) response.get("section-labels");
            if (sectionLabels == null || sectionLabels.isEmpty()) {
                throw new IllegalStateException(
                        "travel.chat.response.section-labels 未配置或为空（E-148 fail-fast：拒绝空标签集）");
            }
            return sectionLabels;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SectionLabels 装载 IO 失败", e);
        }
    }
}
