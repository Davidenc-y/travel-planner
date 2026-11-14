package com.travel.planning.event;

import com.agentic.framework.etl.event.EventBusPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

/**
 * CN-audit4（E-168 家族第 8 例修复，2026-11-14）：EventBusPort 运行时路由装配。
 *
 * <p>缺陷：CN-E5 交付的 {@link DualEventBus} 仅是普通类（javadoc 声明 @Primary 路由角色，
 * 但全仓无 @Component/@Bean 声明）——生产从未装配；且 mode∈{rabbit,dual} 下存在两个
 * EventBusPort bean（redisStreamEventBus+rabbitEventBus）无 @Primary，若 mode 真被载入
 * 反而会因类型歧义 boot 失败（单测手工构造掩盖=E-168 家族装配盲区第 8 例）。</p>
 *
 * <p>修复形态=运行时路由（优于静态双装配）：本配置无条件注册 {@code @Primary} 路由 bean，
 * 每次发布按 {@code travel.eventbus.mode}（兼容 {@code type=rabbit}）现值分派——
 * redis=仅主通道；dual=redis 主+rabbit 影子；rabbit=仅 rabbit。切换 mode 经 Nacos 热更后
 * 无需重启即生效（E7 操作卡 P4 切换窗语义升级）；rabbit 通道缺失时 WARN+redis 兜底
 * （fail-open，与 CB 语义一致）。</p>
 */
@Configuration
public class EventBusRoutingConfig {

    @Bean
    @Primary
    public EventBusPort modeRoutingEventBus(
            @Qualifier("redisStreamEventBus") EventBusPort redisBus,
            @Qualifier("rabbitEventBus") ObjectProvider<EventBusPort> rabbitProvider,
            Environment environment) {
        return new DualEventBus(redisBus, rabbitProvider.getIfAvailable(), environment);
    }
}
