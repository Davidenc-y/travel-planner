package com.travel.planning.service.admin;

import com.agentic.framework.trace.spi.TraceStore;
import com.travel.common.repository.AgentTraceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 追溯存储业务侧装配（BK-5b R19 store 选择拆分：框架侧留 log 分支
 * {@code travel.trace.store=log}；本配置供 mysql 分支——同键两模块互斥激活，
 * matchIfMissing=true 保持现缺省 mysql 语义，Bean 图等价）。
 */
@Configuration
@ConditionalOnProperty(name = "travel.trace.store", havingValue = "mysql", matchIfMissing = true)
public class TracePersistenceConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TraceStore traceStore(AgentTraceMapper agentTraceMapper) {
        return new MysqlTraceStore(agentTraceMapper);
    }
}
