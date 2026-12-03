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

    /** 城市名后缀剥离表（长在前；CityNames/QU/Normalizer 共用单源）。 */
    private List<String> citySuffixes = List.of(
            "特别行政区", "自治州", "自治县", "地区", "矿区", "林区", "市", "盟", "县", "区", "旗", "省");

    /** 高德行政目录取到的层级名（缺省=现四级全取）。 */
    private List<String> catalogLevels = List.of("省", "市", "区", "县");

    /** CW 审计修复：属性绑定完成后同步 CityNames 静态后缀表（避免 @Bean 构造期尚未绑定 YML/Nacos 值）。 */
    @PostConstruct
    public void syncCityNames() {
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
