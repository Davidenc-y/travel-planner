package com.travel.domain.guard;

import java.util.List;

/**
 * BZ-1b 迁移壳（R5-2 定版）：本体已直迁 com.agentic.framework.core.content.GuardService
 * （判定语义逐字节等价）。纯 extends 空壳零注解（@Service 装配移 GuardDomainConfig @Bean），
 * deprecated 保本地测试树旧 import 编译（R1-4 补：本地树零迁移）。
 */
@Deprecated
public class GuardService extends com.agentic.framework.core.content.GuardService {

    public GuardService(GuardProperties properties, List<com.agentic.framework.core.content.GuardRule> rules) {
        super(properties, rules);
    }
}
