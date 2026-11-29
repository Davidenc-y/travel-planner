package com.travel.planning.event;

import com.agentic.framework.etl.event.EventBusPort;
import com.agentic.framework.etl.event.EventEnvelope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;

/**
 * CN-E5：双通道总线——主=redis（失败回退同步执行语义不变）+影子=rabbit（失败仅 WARN
 * 不影响主面）。
 *
 * <p>CN-audit4 修复（2026-11-14，E-168 家族第 8 例）：原实现仅 dual 一种固定行为且从未被
 * 装配（见 {@link EventBusRoutingConfig} 注记）。本类升级为**运行时 mode 路由**：
 * 每次发布按 {@code travel.eventbus.mode} 现值分派（兼容 {@code travel.eventbus.type=rabbit}
 * 旧键）——{@code redis}=仅主通道；{@code dual}=redis 主+rabbit 影子；{@code rabbit}=仅
 * rabbit。rabbit 通道未装配（mode=redis 或 RabbitEventBusConfig 未激活）而请求 rabbit 面
 * 时 WARN+redis 兜底（fail-open）。mode 热切换经 Nacos 即时生效（无需重启）。</p>
 */
@Slf4j
public class DualEventBus implements EventBusPort {

    private final EventBusPort redisBus;

    private final EventBusPort rabbitBus;

    private final Environment environment;

    public DualEventBus(EventBusPort redisBus, EventBusPort rabbitBus, Environment environment) {
        this.redisBus = redisBus;
        this.rabbitBus = rabbitBus;
        this.environment = environment;
    }

    private String effectiveMode() {
        if (environment != null) {
            String mode = environment.getProperty("travel.eventbus.mode");
            if (mode != null && !mode.isBlank()) {
                return mode.trim();
            }
            if ("rabbit".equals(environment.getProperty("travel.eventbus.type"))) {
                // CV-H6⑦：旧键 type 一版保留（WARN；退役随"先迁调用方"时序，G6 payload 注记）
                log.warn("[DualEventBus] 旧键 travel.eventbus.type=rabbit 生效（新键 travel.eventbus.mode 未配）——旧键一版后退役");
                return "rabbit";
            }
        }
        return "redis";
    }

    @Override
    public boolean publish(EventEnvelope envelope) {
        String mode = effectiveMode();
        if ("rabbit".equals(mode)) {
            if (rabbitBus != null) {
                return rabbitBus.publish(envelope);
            }
            log.warn("[DualEventBus] mode=rabbit 但 rabbit 通道未装配，redis 兜底（fail-open）: type={}",
                    envelope.type());
            return redisBus.publish(envelope);
        }
        boolean main = false;
        try {
            main = redisBus.publish(envelope);
        } catch (Exception e) {
            log.warn("[DualEventBus] redis 主通道异常（回退同步执行语义不变）: type={}, error={}",
                    envelope.type(), e.getMessage());
        }
        if ("dual".equals(mode) && rabbitBus != null) {
            try {
                boolean shadow = rabbitBus.publish(envelope);
                log.info("[DualEventBus] rabbit 影子发送: type={}, sent={}", envelope.type(), shadow);
            } catch (Exception e) {
                log.warn("[DualEventBus] rabbit 影子发送失败（不影响主面）: type={}, error={}",
                        envelope.type(), e.getMessage());
            }
        }
        return main;
    }
}
