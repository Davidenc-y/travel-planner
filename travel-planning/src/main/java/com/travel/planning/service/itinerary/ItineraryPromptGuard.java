package com.travel.planning.service.itinerary;

import com.agentic.framework.core.content.UserFence;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** CQ-B1：planning 面拼装出口单点守护（对齐 chat 面 BT-7b 消毒+用户段围栏）。
 *  顺序铁则：sanitize（removal-only）在前、fence（ADD 定界）在后（反序会剥掉定界符）。
 *  词表面：CV-F4（op2）改复用已装配的框架消毒端口 {@link com.agentic.framework.core.content.ContentSanitizerPort}
 *  （chat-domain MemorySanitizerWiring @Bean 单源；planning 专用空词表键
 *  travel.guard.prompt-injection.block-keywords 在本类退役——词表与 chat 面同源）。
 *  启用词表时须扩 E-158 词表闸至三面（§十可选项）。
 *  消费方=ItineraryGenerationOrchestrator 与 ItineraryResumeCoordinator 两处出口。 */
@Slf4j
@Component
public class ItineraryPromptGuard {

    private final com.agentic.framework.core.content.ContentSanitizerPort contentSanitizer;

    @Value("${travel.planning.prompt-guard.enabled:true}")
    private boolean enabled;

    /** CX-F3b op8：围栏开关联通闸（原硬编码 true；与其它守卫入口同闸键形态。
     *  初值 true=与 @Value 缺省一致——直构测试无 Spring 注入时保持围栏开启原语义） */
    @Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled = true;

    public ItineraryPromptGuard(com.agentic.framework.core.content.ContentSanitizerPort contentSanitizer) {
        this.contentSanitizer = contentSanitizer;
    }

    /** 旧序前置（profile→weather→userInput）；关闭=逐字节旧语义透传。 */
    public String guard(String profileContext, String weatherContext, String userInput) {
        String composed = userInput;
        for (String seg : new String[]{profileContext, weatherContext}) {
            if (seg != null && !seg.isBlank()) { composed = seg + "\n\n" + composed; }
        }
        if (!enabled || composed == null) { return composed; }
        String sanitized = contentSanitizer.sanitize(composed);
        // 收缩>10% 记 warn（chat 面 BT-7b 同款观测，供审计窗核查词表误伤；@Slf4j）
        if (sanitized.length() * 10 < composed.length() * 9) {
            log.warn("[ItineraryPromptGuard] 消毒收缩超 10%: before={}, after={}",
                    composed.length(), sanitized.length());
        }
        return UserFence.wrap(userFenceEnabled, sanitized);
    }
}
