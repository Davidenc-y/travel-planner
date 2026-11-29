package com.travel.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * CV-G4a：同行人类型规范值约束——值域=travel.chat.word-lists.fact.party-canonical
 * 的规范值集合（ChatWordLists 单源装填；PreferenceTagsDTO 码内 @Pattern 枚举 retired）。
 */
@Documented
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PartyCanonicalValueValidator.class)
public @interface PartyCanonicalValue {

    String message() default "同行人类型非法";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
