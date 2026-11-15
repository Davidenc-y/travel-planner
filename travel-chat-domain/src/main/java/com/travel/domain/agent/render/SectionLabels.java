package com.travel.domain.agent.render;
import com.travel.domain.agent.executors.SupervisorGraphExecutor;
import com.travel.domain.agent.executors.SupervisorStreamExecutor;
import com.travel.domain.agent.executors.AbstractSupervisorExecutor;
import com.travel.domain.agent.executors.DirectAnswerExecutor;
import com.travel.domain.agent.executors.StreamRouteSupport;
import com.travel.domain.agent.render.SupervisorResponseFormatter;
import com.travel.domain.agent.render.TravelSupervisorResponseRenderer;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.domain.agent.guard.QuotaShortCircuitInterceptor;
import com.travel.domain.agent.guard.RateLimitDegradeInterceptor;
import com.travel.domain.agent.guard.CircuitExemptions;
import com.travel.domain.agent.support.PlanningHeuristics;
import com.travel.domain.agent.support.DestinationContext;
import com.travel.domain.agent.support.DoneKeys;
import com.travel.domain.agent.support.UserFence;
import com.travel.domain.agent.support.DegradeMarkers;
import com.travel.domain.agent.TravelSupervisorAgent;
import com.travel.domain.agent.AbstractReactSubAgent;

import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.Map;

/**
 * CL-C4：节标签 yml 单源静态承载（生成面三站点共用——Formatter/构建器/Mindmap 静态与
 * bean 面经此读 yml；lazy 自装载=classpath application-chat.yml 直读，双进程同源）。
 *
 * <p>载体键 {@code travel.chat.response.section-labels}（Map 形态，分键零行为统一：
 * hotel-suggestion=住宿建议 与 hotel=住宿、total-cost=总费用 与 total=总计 并存——
 * 三站点现词面不一致的零行为统一，R16 预检披露）。空/缺失=ISE fail-fast（E-148）。
 * E-169：main 树标签字面量仅存 yml。</p>
 */
public final class SectionLabels {

    private static volatile Map<String, String> labels;

    private SectionLabels() {
    }

    /** 标签读取（缺键=ISE；lazy 自装载保证生产/测试同源）。 */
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

    /** 测试镜像面（显式注入，覆盖 classpath 面）。 */
    public static void setForTest(Map<String, String> configured) {
        labels = configured == null ? null : Map.copyOf(configured);
    }

    private static Map<String, String> loadFromClasspath() {
        try (InputStream in = com.travel.domain.agent.render.SectionLabels.class.getClassLoader()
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
            @SuppressWarnings("unchecked")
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
