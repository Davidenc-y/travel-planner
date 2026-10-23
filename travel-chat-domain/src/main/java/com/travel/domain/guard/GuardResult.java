package com.travel.domain.guard;

/**
 * BZ-1b 迁移壳（R5-2 定版）：本体已直迁 com.agentic.framework.core.content.GuardResult（record）。
 * record 不可继承——本壳为同形镜像（组件/工厂逐字节等价），deprecated 保本地测试树
 * 旧 import 独立使用编译；与框架类型混用的测试面随迁移修正（BZ-1a 同判例）。
 */
@Deprecated
public record GuardResult(boolean allowed, String reason) {

    public static GuardResult allow() {
        return new GuardResult(true, null);
    }

    public static GuardResult deny(String reason) {
        return new GuardResult(false, reason);
    }
}
