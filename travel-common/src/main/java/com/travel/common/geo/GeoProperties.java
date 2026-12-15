package com.travel.common.geo;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * CW-E2：geo 后缀/目录层级配置单源（travel.geo.*；长在前消除"依赖 yml 降序"隐式约束）。
 */
@Component
@ConfigurationProperties(prefix = "travel.geo")
public class GeoProperties {

    /** 城市名后缀剥离表（CY-E3 op5：码内默认表退役→空表；committed yml 单源；
     *  空=启动失败 @PostConstruct fail-fast，写法照 AttractionGroundingChecker 单源纪律）。 */
    private List<String> citySuffixes = List.of();

    /** 高德行政目录取到的层级名（缺省=现四级全取）。 */
    private List<String> catalogLevels = List.of("省", "市", "区", "县");

    /** CY-E2：县域短名前置语境词（缺省不含单字"去/到"——"想去"误中湖南桃源县判例）；绑定后同步解析钩子 */
    private List<String> regionContextPrefixes = List.of(
            "想去", "要去", "前往", "回到", "来到", "去玩", "去逛", "打算去", "计划去", "准备去");
    /** CY-E2：县域短名后置语境词 */
    private List<String> regionContextSuffixes = List.of(
            "旅游", "旅行", "景点", "攻略", "行程", "民宿", "酒店", "有什么", "有哪些", "玩");

    public List<String> getRegionContextPrefixes() {
        return regionContextPrefixes;
    }

    public void setRegionContextPrefixes(List<String> regionContextPrefixes) {
        this.regionContextPrefixes = regionContextPrefixes;
    }

    public List<String> getRegionContextSuffixes() {
        return regionContextSuffixes;
    }

    public void setRegionContextSuffixes(List<String> regionContextSuffixes) {
        this.regionContextSuffixes = regionContextSuffixes;
    }

    /** CW 审计修复：属性绑定完成后同步 CityNames 静态后缀表（避免 @Bean 构造期尚未绑定 YML/Nacos 值）。 */
    @PostConstruct
    public void syncCityNames() {
        // CY-E3 op5：空=启动失败（后缀剥离面空表=识别链静默劣化，禁）
        if (this.citySuffixes == null || this.citySuffixes.isEmpty()) {
            throw new IllegalStateException(
                    "travel.geo.city-suffixes 未配置（后缀剥离表单源在 committed yml；空=识别链静默劣化）");
        }
        com.travel.common.util.CityNames.setSuffixes(this.citySuffixes);
    }

    public List<String> getCitySuffixes() {
        return citySuffixes;
    }

    public void setCitySuffixes(List<String> citySuffixes) {
        this.citySuffixes = citySuffixes;
    }

    public List<String> getCatalogLevels() {
        return catalogLevels;
    }

    public void setCatalogLevels(List<String> catalogLevels) {
        this.catalogLevels = catalogLevels;
    }
}
