package com.agentic.framework.lock.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * BD-1：方法级分布式锁注解（由 AgenticLockAspect 拦截，经 LockPort 多态分派；
 * 无 LockPort 注入时零侵入放行）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AgenticLock {

    /** 锁名，支持 #{#param.field} SpEL 片段（业界惯例）。 */
    String name();

    LockStrategy strategy() default LockStrategy.FAIL_FAST;

    long waitSeconds() default 3;

    /** -1=看门狗/无租期依赖实现语义；>0=显式租期防锁内慢调用。 */
    long leaseSeconds() default -1;
}
