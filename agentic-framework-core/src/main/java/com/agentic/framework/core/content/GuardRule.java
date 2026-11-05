package com.agentic.framework.core.content;

/**
 * 防护规则 SPI（BZ-1b 直迁，签名与宿主原接口逐字节等价）。
 *
 * <p>新规则只需实现本接口并经业务侧装配（组件扫描或 @Bean 收集为 List）即可；
 * 本接口即框架防护扩展边界。</p>
 *
 * <p>中立性：纯接口零 Spring 注解零业务键。</p>
 *
 * <p>CL-D2 顺序契约：规则间无序依赖——GuardService 按装配收集序执行；如需确定性顺序，
 * 在业务装配面（@Bean 声明序/@Order 注解）承载，接口本体不携带序语义。</p>
 */
public interface GuardRule {

    /** 规则唯一名 */
    String name();

    /** 校验输入；allowed=false 时携带拒绝原因 */
    GuardResult check(String userId, String input);

    /** CK-C1：词表热重载可选钩子（框架零词表语义=默认空实现；实现方 volatile 词面交换）。 */
    default void reload(GuardProperties props) {
    }
}
