package com.travel.common.nacos;

import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationNotFoundException;
import org.springframework.boot.context.config.ConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.ConfigDataResource;
import org.springframework.boot.context.config.ConfigDataResourceNotFoundException;
import org.springframework.boot.context.config.Profiles;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Nacos 配置导入的启动加固入口：排在 Spring Cloud Alibaba 的 {@code nacos:} 解析器之前，
 * 把 {@code nacos:} location 交给加固子类处理（说明见 {@link HardenedNacosConfigDataLocationResolver}）。
 *
 * <p>为什么多一层：{@code spring.factories} 里的解析器会被 Boot 无条件实例化，而 travel-common
 * 只在编译期需要 SCA 类型（provided，不传递）。没有 Nacos starter 的类路径（如 chat-domain 的
 * 测试上下文）上，本类必须能被加载且保持沉默——所以 SCA 类型只出现在隔离层
 * {@link Support} 里，先探类是否在场再实例化；不在场则本解析器对任何 location 都不认领，
 * Boot 转而询问后序解析器，行为与引入前逐字节一致。</p>
 *
 * <p>排序事实（Spring Boot 3.5.0 源码）：{@code SpringFactoriesLoader.load} 对解析器按
 * {@code AnnotationAwareOrderComparator} 排序后，取第一个 {@code isResolvable} 为真的解析器；
 * SCA 自带解析器的 order 是 -1。</p>
 */
public final class NacosStartupHardeningResolver
        implements ConfigDataLocationResolver<ConfigDataResource>, Ordered {

    /** 先于 SCA 自带解析器（其 getOrder()=-1）。 */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;

    private final ConfigDataLocationResolver<? extends ConfigDataResource> delegate;

    public NacosStartupHardeningResolver(DeferredLogFactory logFactory, Binder binder) {
        this(Support.create(logFactory, binder));
    }

    /** 测试注入：直接给出被委托的解析器（null=类路径上没有 SCA）。 */
    NacosStartupHardeningResolver(ConfigDataLocationResolver<? extends ConfigDataResource> delegate) {
        this.delegate = delegate;
    }

    boolean hasDelegate() {
        return delegate != null;
    }

    /** 测试观测：被委托解析器的实际类型（加固子类 / 退回后的 SCA 原解析器）。 */
    Class<?> delegateClass() {
        return delegate == null ? null : delegate.getClass();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public boolean isResolvable(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        return delegate != null && delegate.isResolvable(context, location);
    }

    @Override
    public List<ConfigDataResource> resolve(ConfigDataLocationResolverContext context, ConfigDataLocation location)
            throws ConfigDataLocationNotFoundException, ConfigDataResourceNotFoundException {
        return delegate == null ? List.of() : new ArrayList<>(delegate.resolve(context, location));
    }

    @Override
    public List<ConfigDataResource> resolveProfileSpecific(ConfigDataLocationResolverContext context,
            ConfigDataLocation location, Profiles profiles) throws ConfigDataLocationNotFoundException {
        return delegate == null ? List.of() : new ArrayList<>(delegate.resolveProfileSpecific(context, location, profiles));
    }

    /** 隔离层：SCA 类型只能出现在本类与加固子类里——外层类要能在没有 SCA 的类路径上被加载。 */
    private static final class Support {

        private static final String SCA_RESOLVER_CLASS = "com.alibaba.cloud.nacos.configdata.NacosConfigDataLocationResolver";

        private Support() {
        }

        static ConfigDataLocationResolver<? extends ConfigDataResource> create(DeferredLogFactory logFactory,
                Binder binder) {
            // 用加载了本类的那套类路径来判断：Boot 正是从同一个类路径上读到 spring.factories 的
            ClassLoader classLoader = NacosStartupHardeningResolver.class.getClassLoader();
            if (logFactory == null || !ClassUtils.isPresent(SCA_RESOLVER_CLASS, classLoader)) {
                return null;
            }
            try {
                return new HardenedNacosConfigDataLocationResolver(logFactory,
                        NacosStartupHardeningSettings.from(binder));
            } catch (RuntimeException e) {
                // 加固面自身装配失败（如 max-wait 配了非法值）不得影响启动：退回 SCA 原解析器=引入前行为
                logFactory.getLog(NacosStartupHardeningResolver.class).warn(
                        "[Nacos 启动加固] 加固未生效（退回原解析器），请检查 travel.nacos.startup-hardening.*："
                                + e.getClass().getSimpleName());
                return new com.alibaba.cloud.nacos.configdata.NacosConfigDataLocationResolver(logFactory);
            }
        }
    }
}
