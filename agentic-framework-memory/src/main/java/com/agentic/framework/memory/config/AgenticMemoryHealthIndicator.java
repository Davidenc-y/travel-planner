package com.agentic.framework.memory.config;

import com.agentic.framework.memory.sessionstore.SessionStorePort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * 框架记忆健康指示器（BG-4b）：SessionStorePort ping=只读存在性查询。
 *
 * <p>端口为写入面 API（createSession/listMessages 等），健康探针取零写入形态：
 * findBySessionId(探针键) 单条只读查询——null 返回即证明端口与持久层通路存活
 * （探针键为不会存在的会话 id，零 DML 面）。上下文无 SessionStorePort bean 时报
 * unknown（纯 Redis 短期记忆消费者属合法形态）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public class AgenticMemoryHealthIndicator implements HealthIndicator {

    /** 探针会话 id（UUID 形态占位，永不与真实会话碰撞）。 */
    static final String PROBE_SESSION_ID = "agentic-health-probe-0000-0000-000000000000";

    private final ObjectProvider<SessionStorePort> sessionStoreProvider;

    public AgenticMemoryHealthIndicator(ObjectProvider<SessionStorePort> sessionStoreProvider) {
        this.sessionStoreProvider = sessionStoreProvider;
    }

    @Override
    public Health health() {
        SessionStorePort port = sessionStoreProvider.getIfAvailable();
        if (port == null) {
            return Health.unknown().withDetail("reason", "no SessionStorePort bean in context").build();
        }
        try {
            port.findBySessionId(PROBE_SESSION_ID);
            return Health.up()
                    .withDetail("store", port.getClass().getSimpleName())
                    .withDetail("probe", "readonly-lookup-ok")
                    .build();
        } catch (Exception ex) {
            return Health.down(ex)
                    .withDetail("store", port.getClass().getSimpleName())
                    .build();
        }
    }
}
