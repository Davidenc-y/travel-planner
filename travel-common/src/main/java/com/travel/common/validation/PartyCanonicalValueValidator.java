package com.travel.common.validation;

import com.travel.common.config.ChatWordLists;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * CV-G4a：party 规范值域单源=ChatWordLists.fact.party-canonical 规范值集合。
 * ① Spring 校验工厂（生产/@WebMvcTest）→ @Autowired 注入直读；
 * ② 非 Spring 校验工厂（直构测试）→ ChatWordLists.validate() 装填的静态载体兜底
 *    （fromShippedYml 与生产 @PostConstruct 恒先装填）；
 * ③ 两路皆空=未装配词表的测试态 fail-open 放行（生产 validate() 对 party-canonical
 *    fail-fast 非空，两路恒有值；空载体面计数披露于提交说明）。
 */
public class PartyCanonicalValueValidator implements ConstraintValidator<PartyCanonicalValue, String> {

    private static final Set<String> STATIC_HOLDER = new CopyOnWriteArraySet<>();

    @Autowired(required = false)
    private ChatWordLists chatWordLists;

    /** CV-G4a：非 Spring 校验工厂兜底装填（validate() 调用）。 */
    public static void install(Set<String> canonicalValues) {
        STATIC_HOLDER.clear();
        STATIC_HOLDER.addAll(canonicalValues);
    }

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null) {
            return true; // null 语义同旧 @Pattern（可空字段；空串仍须命中值域）
        }
        if (chatWordLists != null) {
            return Set.copyOf(chatWordLists.getFact().getPartyCanonical().values()).contains(value);
        }
        if (STATIC_HOLDER.isEmpty()) {
            return true; // ③ 两路皆空=fail-open（见类注）
        }
        return STATIC_HOLDER.contains(value);
    }
}
