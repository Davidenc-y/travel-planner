package com.agentic.framework.core.guard;

/**
 * 配额守卫端口（F110-B，M12-0 自宿主业务侧 util 下沉）。
 *
 * <p>本地内存实现（重启归零）或 Redis 持久实现（重启/多实例不归零）；
 * 宿主各业务模块的 Redis 实现保留在模块内，接口统一由本框架提供。</p>
 */
public interface QuotaGuard {

    /** 尝试获取一次配额；false=已超限（调用方停止请求） */
    boolean tryAcquire();

    int used();

    int limit();
}
