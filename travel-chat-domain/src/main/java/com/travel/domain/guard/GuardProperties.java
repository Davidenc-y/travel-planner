package com.travel.domain.guard;

/**
 * BZ-1b 迁移壳（R5-2 定版）：本体已直迁 com.agentic.framework.core.content.GuardProperties。
 * 纯 extends 空壳零注解（继承 setter 保本地测试树 {@code new GuardProperties()} 形态编译）；
 * 委托不得带 @ConfigurationProperties（双前缀绑定+双 bean 注入歧义——R5-2）。
 */
@Deprecated
public class GuardProperties extends com.agentic.framework.core.content.GuardProperties {
}
