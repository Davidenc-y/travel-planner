package com.agentic.framework.lock.core;

import java.util.function.Supplier;

/**
 * X-7a：分布式锁端口（端口/适配器分离——业务依赖接口，实现可替换）。
 *
 * <p>获取失败时的行为由适配器定义并留档：NoOp=进程内 synchronized 串行（单实例现状）；
 * Redisson=tryLock 失败按现状语义执行不阻塞（正确性由业务层乐观锁兜底）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public interface LockPort {

    /**
     * 在 key 对应锁的保护下执行 action 并返回其结果（异常原样上抛由实现保证语义一致）。
     *
     * @param key    锁业务键（适配器可加命名空间前缀，如 travel:lock:）
     * @param action 受保护动作
     * @param <T>    action 返回类型
     * @return action 的返回值
     */
    <T> T executeWithLock(String key, Supplier<T> action);

    /**
     * BD-1 接口 v2：带等待/租期/失败分流参数的扩展锁语义（默认退化为既有 executeWithLock=向后兼容，
     * 实现方按自身能力覆写——NoOp 走本 default，Redisson/RedisSetnx 各自覆写）。
     *
     * @param key              锁业务键（适配器可加命名空间前缀）
     * @param waitSeconds      获取锁最长等待秒数（0=立即尝试一次）
     * @param leaseSeconds     租期秒数（-1=看门狗/实现兜底语义）
     * @param proceedOnFailure 获取失败时是否照常执行（true=fail-open，false=抛业务异常）
     * @param action           受保护动作
     * @param <T>              action 返回类型
     * @return action 的返回值
     */
    default <T> T trySupply(String key, long waitSeconds, long leaseSeconds, boolean proceedOnFailure,
                            Supplier<T> action) {
        return executeWithLock(key, action);
    }

    /**
     * BD-audit1（P0-③ 定稿）：SKIP 语义第三通道——获锁执行 action；未获锁【不执行】返回 null。
     * 三通道语义完备化：proceedOnFailure=true（照常执行）/false（抛 40901）/本方法（让位返回 null）。
     * 定时任务防重（SKIP_AFTER_RETRY）的"他实例在跑即本轮让位"依赖本方法。
     */
    default <T> T trySupplyOrSkip(String key, long waitSeconds, long leaseSeconds, Supplier<T> action) {
        return executeWithLock(key, action);
    }
}
