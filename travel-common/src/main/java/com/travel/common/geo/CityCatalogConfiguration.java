package com.travel.common.geo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * CV 审计修复（G2 开关决策评估时抓出）：{@link CityCatalog} 的装配面。
 *
 * <p>G2b 的四个载体（ChatWordLists / QueryUnderstandingProperties / RagRouteProperties / CrawlProperties）
 * 都是 optional 注入，但全仓从未注册这个 bean——{@code travel.geo.city-catalog.enabled} 置 true 时
 * 四载体拿到的仍是 null，开关在生产里是死接线（既有测试全部 {@code new CityCatalog(true)} 直构，
 * 没有任何测试启动上下文）。</p>
 *
 * <p>注册面：开关=true 才装配（缺资源文件 fail-fast）；默认 false=不装配=完全旧行为。
 * planning / knowledge 经 {@code scanBasePackageClasses(CommonMarker)} 扫描 {@code com.travel.common}；
 * crawl 只扫自身包，经 {@code @Import} 显式引入。</p>
 */
@Configuration
@ConditionalOnProperty(name = "travel.geo.city-catalog.enabled", havingValue = "true")
public class CityCatalogConfiguration {

    @Bean
    @ConditionalOnMissingBean(CityCatalog.class)
    public CityCatalog cityCatalog(GeoProperties geoProps) {
        CityCatalog catalog = new CityCatalog(true);
        // CY-E2 op4：县域目的地回退钩子安装（目录装配后；语境词表经 GeoProperties 注入）
        com.travel.common.util.CityNames.setRegionResolver(text -> catalog.resolveRegionDestination(
                text,
                geoProps.getRegionContextPrefixes() == null ? java.util.Set.of() : new java.util.HashSet<>(geoProps.getRegionContextPrefixes()),
                geoProps.getRegionContextSuffixes() == null ? java.util.Set.of() : new java.util.HashSet<>(geoProps.getRegionContextSuffixes())));
        return catalog;
    }

    /**
     * CW-E2 + CW 审计修复：仅在宿主未通过组件扫描注册 {@link GeoProperties}（如 travel-crawl
     * 仅 @Import 本类而不扫 CommonMarker）时兜底装配，避免 Spring Boot 3 下与
     * {@code @Component GeoProperties} 同名双注册触发 BeanDefinitionOverrideException。
     * CityNames 静态后缀表同步移至 {@link GeoProperties#syncCityNames()}（绑定后 @PostConstruct）。
     */
    @Bean
    @ConditionalOnMissingBean(GeoProperties.class)
    public GeoProperties geoProperties() {
        return new GeoProperties();
    }
}
