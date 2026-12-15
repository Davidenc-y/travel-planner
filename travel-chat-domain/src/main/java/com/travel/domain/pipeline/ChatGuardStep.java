package com.travel.domain.pipeline;

import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.core.content.GuardService; // BZ-1b: migrated, bean via GuardDomainConfig
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * M3-10：MessagePipeline 第三步切片——步骤 1「安全防护」。
 * 将 Guard 检查从 ChatService 抽出为独立可测步骤。
 */
@Slf4j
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

    /** CY-D6 op3：守卫 WARN/DENY 日计数（RagQualityCounters optional；缺位=直构面跳过） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.memory.knowledge.RagQualityCounters ragQualityCounters;

    /** CW-E5a：WARN 计数 Micrometer 注册表（optional=直构测试 null 安全跳过）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meterRegistryProvider;

    /** CV-F2（op1）：统一长度闸（键 travel.guard.max-message-chars，默认 2000；
     *  流式端点既有 200 字上限在控制器面保持不变——两闸独立面）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.max-message-chars:2000}")
    private int maxMessageChars;

    void check(Long userId, String message) {
        // CV-F2（op1）：JSON 路径现无上限→统一受闸（超限 40001）；
        // 直构/未装配面 maxMessageChars=0 → 视为未设（不拒绝，防直构测试断闸）
        if (maxMessageChars > 0 && message != null && message.length() > maxMessageChars) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "消息过长（≤" + maxMessageChars + "字），请精简后重试");
        }
        var guard = guardService.check(String.valueOf(userId), message);
        // CV-F3（op4）/ CW-E5a：WARN 态放行+计数（Micrometer travel.guard.warn.total{category}）
        if (guard.allowed() && guard.category() != null) {
            log.info("[ChatGuard] WARN 放行: category={}, reason={}", guard.category(), guard.reason());
            try {
                io.micrometer.core.instrument.MeterRegistry registry = meterRegistryProvider == null
                        ? null : meterRegistryProvider.getIfAvailable();
                if (registry != null) {
                    io.micrometer.core.instrument.Counter.builder("travel.guard.warn.total")
                            .tag("category", guard.category().name())
                            .register(registry)
                            .increment();
                }
            } catch (Exception ignored) {
                // 观测面失败不阻断（best-effort）
            }
            // CY-D6 op3：WARN 类别日计数（与 Micrometer 计数并列；空类别与 DENY 分支同记 unknown——
            // 看板清单按 GuardCategory 展开，没有 "null" 这个键）
            if (ragQualityCounters != null) {
                ragQualityCounters.recordGuardWarn(String.valueOf(
                        guard.category() == null ? "unknown" : guard.category()).toLowerCase());
            }
            return;
        }
        if (!guard.allowed()) {
            // CV-F3（op2）：出码按 category 单源（理由串保留供日志不参与出码）；
            // category=null（旧调用面）→40305 兜底（CK-B3/CT-A3 判例族语义归属复核：
            // 40305=毒性 deny 面、40308=注入/PII 面——与本表一致）
            int code = switch (guard.category() == null ? null : guard.category()) {
                case null -> 40305;
                // CV-F3 判例归属复核（方案 op2 授权"与本表不符以判例为准"）：CK-B3=
                // 注入分支 40308（GUARD_INJECTION_BLOCKED）——PROMPT_INJECTION/PII 走 40308，
                // 毒性族（TOXICITY/VOCAB/OBFUSCATION）走 40305
                case PROMPT_INJECTION, PII ->
                        com.travel.common.exception.ErrorCode.GUARD_INJECTION_BLOCKED.code();
                case TOXICITY, VOCAB, OBFUSCATION -> 40305;
                case INPUT_TOO_LONG -> 40001;
            };
            try {
                io.micrometer.core.instrument.MeterRegistry registry = meterRegistryProvider == null
                        ? null : meterRegistryProvider.getIfAvailable();
                if (registry != null) {
                    // CX-B6：守卫 DENY 指标（与同文件 WARN 计数器同构，best-effort）
                    io.micrometer.core.instrument.Counter.builder("travel.guard.deny.total")
                            .tag("category", guard.category() == null ? "unknown" : guard.category().name())
                            .register(registry)
                            .increment();
                }
            } catch (Exception ignored) {
                // 观测面失败不阻断（best-effort）
            }
            // CY-D6 op3：DENY 类别日计数（与 Micrometer 计数并列）
            if (ragQualityCounters != null) {
                ragQualityCounters.recordGuardDeny(
                        String.valueOf(guard.category() == null ? "unknown" : guard.category()).toLowerCase());
            }
            throw new BusinessException(code, guard.reason());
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
