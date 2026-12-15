package com.travel.planning.event;

import com.agentic.framework.etl.event.EventBusPort;
import com.agentic.framework.etl.event.EventEnvelope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/**
 * Y-3b：事件总线 rabbit 通道装配（writeback 试点）。
 *
 * <p><b>E-33 关闭态等价</b>：{@code travel.eventbus.type=redis}（默认，键缺省同值）时
 * 本配置零装配——RabbitEventBus/StreamBridge 桥接 Bean 均不存在；spring-cloud-stream
 * binder 无 binding 配置=惰性零连接；{@code management.health.rabbit.enabled=false}
 * 显式默认关（r1：防 actuator 聚合 rabbit 健康误报 DOWN）。</p>
 *
 * <p>travel.eventbus.mode=rabbit 时装配 {@link RabbitEventBus}：spring-cloud-stream {@link StreamBridge}
 * 发 {@link #TRAVEL_EVENT_CHANNEL} channel，信封整体 JSON 化为消息载荷（type/key/payloadJson/ts
 * 全量传输——redis 通道仅扁平 type+载荷字段，两通道消息体不同属预期，对照实弹见 Y-3d）。
 * 发布失败返回 false 不抛出（EventBusPort 契约，调用方回退同步执行）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Configuration
@ConditionalOnExpression("'${travel.eventbus.mode:redis}'.equals('rabbit') || '${travel.eventbus.mode:redis}'.equals('dual')")
public class RabbitEventBusConfig {

    /** rabbit 通道名（StreamBridge 目标 binding；队列拓扑与实弹归审计，见 RabbitMQ实弹手册） */
    public static final String TRAVEL_EVENT_CHANNEL = "travel-event";

    // CH-C1③: shared mapper from JsonUtils (bare new ObjectMapper retired)
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = com.travel.common.util.JsonUtils.getMapper();

    /**
     * Y-3c：路由消解——mode=rabbit 时 RedisStreamEventBus（@Component 无条件）与本 Bean
     * 并存为两个 EventBusPort，@Primary 使 Publisher 的单点注入路由到 rabbit 通道；
     * 默认 mode=redis 时本配置零装配、唯一 Bean=RedisStreamEventBus（注入无歧义）。
     */
    /** CW-G1b：publisher confirm nack 指标名 */
    static final String PUBLISH_NACK_METRIC = "travel.eventbus.publish.nack";

    @Bean
    // CN-E5：@Primary 移除——DualEventBus @Primary 路由按 mode（本 bean 降为普通 bean 供 Dual 组装）
    public EventBusPort rabbitEventBus(StreamBridge streamBridge,
            org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistryProvider,
            org.springframework.beans.factory.ObjectProvider<org.springframework.amqp.rabbit.core.RabbitTemplate> rabbitTemplateProvider) {
        io.micrometer.core.instrument.MeterRegistry meterRegistry = meterRegistryProvider.getIfAvailable();
        org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate = rabbitTemplateProvider.getIfAvailable();
        if (rabbitTemplate != null) {
            rabbitTemplate.setConfirmCallback((correlationData, ack, cause) ->
                    handlePublishConfirm(meterRegistry, correlationData, ack, cause));
        }
        return new RabbitEventBus(streamBridge, meterRegistry);
    }

    /** CW-G1b（D1）：publisher confirm 回调——nack 时计数 travel.eventbus.publish.nack + WARN，不抛异常。 */
    static void handlePublishConfirm(io.micrometer.core.instrument.MeterRegistry meterRegistry,
            org.springframework.amqp.rabbit.connection.CorrelationData correlationData,
            boolean ack, String cause) {
        if (ack) {
            return;
        }
        log.warn("[RabbitEventBus] broker publish nack: correlationId={}, cause={}",
                correlationData == null ? null : correlationData.getId(), cause);
        if (meterRegistry != null) {
            try {
                meterRegistry.counter(PUBLISH_NACK_METRIC).increment();
            } catch (Exception ignored) {
                // 观测失败不阻断回调线程
            }
        }
    }

    /**
     * rabbit 通道实现：信封 JSON → StreamBridge 发 travel-event。
     *
     * <p>CN-E4：发端观测留痕——发送失败/异常双计数（travel.eventbus.rabbit.publish.fail/
     * .exception，MeterRegistry 可选=null 安全）+WARN 既有面保留；javadoc 披露
     * publisher-confirm=none 语义边界（StreamBridge 默认不等 broker confirm——影子期
     * Redis 兜底语义不变；rabbit-only 收尾窗再评估 correlated confirm——BA §⑦ 先例）。</p>
     */
    static class RabbitEventBus implements EventBusPort {

        private final StreamBridge streamBridge;

        private final io.micrometer.core.instrument.MeterRegistry meterRegistry;

        RabbitEventBus(StreamBridge streamBridge,
                io.micrometer.core.instrument.MeterRegistry meterRegistry) {
            this.streamBridge = streamBridge;
            this.meterRegistry = meterRegistry;
        }

        private void increment(String counter, String outcome) {
            if (meterRegistry == null) {
                return;
            }
            try {
                io.micrometer.core.instrument.Counter.builder(counter)
                        .tag("outcome", outcome)
                        .register(meterRegistry)
                        .increment();
            } catch (Exception ignored) {
                // 观测失败不阻断发布主流程（best-effort）
            }
        }

        @Override
        public boolean publish(EventEnvelope envelope) {
            try {
                boolean sent = streamBridge.send(TRAVEL_EVENT_CHANNEL, MAPPER.writeValueAsString(envelope));
                if (!sent) {
                    log.warn("[RabbitEventBus] StreamBridge 发送失败（未路由到 binding）: type={}, key={}",
                            envelope.type(), envelope.key());
                    increment("travel.eventbus.rabbit.publish", "not_routed");
                }
                return sent;
            } catch (Exception e) {
                log.warn("[RabbitEventBus] 发送异常（调用方回退同步执行）: type={}, key={}, error={}",
                        envelope.type(), envelope.key(), e.getMessage());
                increment("travel.eventbus.rabbit.publish", "exception");
                return false;
            }
        }
    }
}
