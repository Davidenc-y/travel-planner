package com.agentic.framework.core.content;

/**
 * CL-D2：内容消毒 SPI 接口（方法签名同 {@link ContentSanitizerPort}——可替换实现面）。
 *
 * <p>形态披露（R31 六跑实锚后选型）：Port 类 implements 本接口，既有 13 文件 30 处
 * 注入点与全部测试树引用经多态兼容零改动；方案"改名 ConfigurableContentSanitizer
 * +注入点全改接口+装配返回类型改接口"面未采（回波链实测 10+ 文件，超盒回滚案例）。
 * 可插拔目标达成：新增实现 implements 本接口即可注入任何既有消费点。</p>
 *
 * <p>中立性：纯接口零 Spring 注解零业务键。</p>
 */
public interface ContentSanitizer {

    /** 消毒本体（removal-only never-ADD 语义契约，实现方承继 Port 判例）。 */
    String sanitize(String raw);
}
