package com.travel.planning.workflow.validation;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CK-D2b：明文清剿 planning 面属性类——①party-size-map（键 travel.chat.word-lists.fact.party-size-map；
 * 词→人数；空/缺键/未命中=0 跳过校验=现状 default 语义）②meal-factor（键
 * travel.planning.validation.meal-factor〔CV-G1：读者前缀对齐——原 travel.validation.* 死键退役〕；
 * 枚举→系数 Map；空=沿用代码默认并 WARN，数值键 fail-fast 影响启动可用性——方案披露取舍）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.planning.validation")
public class ItineraryValidationProperties {

    /** party-size-map 实际落 chat yml 的 fact 块（两进程共载）；属性类经
     *  travel.chat.word-lists.fact.party-size-map 前缀独立绑定失败——故本字段由
     *  Validator 直读 ChatWordLists（复用 D2a 注入面），此处仅承载 meal-factor。 */
    private Map<String, Double> mealFactor = new LinkedHashMap<>();

    /** CV-G1：餐费校验回退键（默认 true=恢复设计意图；false=回到校验静默失效的旧有效行为） */
    private boolean mealFactorEnabled = true;

    /** CV-G1：绑定后 Map 非空断言（fail-fast——空 Map=餐费校验将静默失效，显性失败优于静默） */
    @jakarta.annotation.PostConstruct
    void assertMealFactorBound() {
        if (mealFactor == null || mealFactor.isEmpty()) {
            throw new IllegalStateException(
                    "travel.planning.validation.meal-factor 未绑定（Map 空=餐费校验将静默失效）");
        }
    }
}
