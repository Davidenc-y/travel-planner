package com.travel.domain.pipeline;

import com.travel.common.exception.BusinessException;
import com.agentic.framework.core.content.GuardService; // BZ-1b: migrated, bean via GuardDomainConfig
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * M3-10：MessagePipeline 第三步切片——步骤 1「安全防护」。
 * 将 Guard 检查从 ChatService 抽出为独立可测步骤。
 */
@Component
@RequiredArgsConstructor
public class ChatGuardStep implements ChatPipelineStep {

    /** B3.2：步骤顺序——F90 步骤 1「安全防护」（依据 R7-pipeline-mapping 现发送链步骤序 1，ChatService :213）。 */
    static final int STEP_ORDER = 1;

    @Override
    public int order() {
        return STEP_ORDER;
    }

    private final GuardService guardService;

    void check(Long userId, String message) {
        var guard = guardService.check(String.valueOf(userId), message);
        if (!guard.allowed()) {
            // CA-4a：毒性防线 deny 独立出码 40305（以规则固定 deny 理由判别——
            // GuardResult 中立 record 不携带码）；CK-B3：注入分支 40302→GUARD_INJECTION_BLOCKED(40308)
            throw new BusinessException(
                    com.travel.domain.guard.ToxicityRule.DENY_REASON.equals(guard.reason())
                            ? 40305 : com.travel.common.exception.ErrorCode.GUARD_INJECTION_BLOCKED.code(),
                    guard.reason());
        }
    }

    /** CJ-B3 试点：管线统一入口——委托 check（CK-B2c：check 已降包级私有，本面=唯一公共入口）。
     *  Guard 中断路径=先调 ctx.interruptSink（L-1 网关断连统一中断出口汇合点，本批埋点
     *  不启用）再原样上抛；放行态返回原 ctx（Guard 无产物字段，零 wither）。 */
    @Override
    public ChatPipelineContext execute(ChatPipelineContext ctx) {
        try {
            check(ctx.userId(), ctx.message());
            return ctx;
        } catch (RuntimeException deny) {
            Runnable sink = ctx.interruptSink();
            if (sink != null) {
                sink.run();
            }
            throw deny;
        }
    }
}
