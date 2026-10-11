package com.agentic.framework.lock.annotation;

import com.agentic.framework.lock.core.LockPort;

import java.util.function.Supplier;

/**
 * BD-1：锁策略枚举（策略多态决定 trySupply 参数组合）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public enum LockStrategy {

    /** 立即尝试，失败照常执行（=现状 RedissonLockPort 语义，迁移安全锚）。 */
    FAIL_OPEN {
        @Override
        public <T> T run(LockPort p, String k, long w, long l, Supplier<T> a) {
            return p.trySupply(k, 0, l, true, a);
        }
    },
    /** 立即尝试，失败抛 BusinessException（操作频繁）。 */
    FAIL_FAST {
        @Override
        public <T> T run(LockPort p, String k, long w, long l, Supplier<T> a) {
            return p.trySupply(k, 0, l, false, a);
        }
    },
    /** 重试 waitTime 后失败=抛超时异常。 */
    FAIL_AFTER_RETRY {
        @Override
        public <T> T run(LockPort p, String k, long w, long l, Supplier<T> a) {
            return p.trySupply(k, w, l, false, a);
        }
    },
    /**
     * BD-audit1（P0-③ 定稿）：重试 waitTime 后仍未获锁=【跳过执行返回 null】（他实例在跑即让位）。
     * 定时任务防重的目标语义；经 trySupplyOrSkip 第三通道实现（原骨架 proceed=true=照常执行属笔误）。
     */
    SKIP_AFTER_RETRY {
        @Override
        public <T> T run(LockPort p, String k, long w, long l, Supplier<T> a) {
            return p.trySupplyOrSkip(k, w, l, a);
        }
    };

    public abstract <T> T run(LockPort p, String key, long waitSec, long leaseSec, Supplier<T> action);
}
