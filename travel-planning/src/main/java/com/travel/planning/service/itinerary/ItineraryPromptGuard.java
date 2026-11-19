package com.travel.planning.service.itinerary;

import com.travel.common.util.UserFence;
import com.agentic.framework.core.content.PromptSanitizers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.Arrays;
import java.util.List;

/** CQ-B1：planning 面拼装出口单点守护（对齐 chat 面 BT-7b 消毒+用户段围栏）。
 *  顺序铁则：sanitize（removal-only）在前、fence（ADD 定界）在后（反序会剥掉定界符）。
 *  词表面：与 chat/knowledge 同键复用（默认空=围栏+控制字符剥离为主防）；
 *  启用词表时须扩 E-158 词表闸至三面（§十可选项）。
 *  消费方=ItineraryGenerationOrchestrator 与 ItineraryResumeCoordinator 两处出口。 */
@Slf4j
@Component
public class ItineraryPromptGuard {
    @Value("${travel.guard.prompt-injection.block-keywords:}")
    private String blockKeywords;

    @Value("${travel.planning.prompt-guard.enabled:true}")
    private boolean enabled;

    /** 旧序前置（profile→weather→userInput）；关闭=逐字节旧语义透传。 */
    public String guard(String profileContext, String weatherContext, String userInput) {
        String composed = userInput;
        for (String seg : new String[]{profileContext, weatherContext}) {
            if (seg != null && !seg.isBlank()) { composed = seg + "\n\n" + composed; }
        }
        if (!enabled || composed == null) { return composed; }
        List<String> words = Arrays.stream(blockKeywords.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        String sanitized = PromptSanitizers.sanitize(composed, PromptSanitizers.buildPatterns(words));
        // 收缩>10% 记 warn（chat 面 BT-7b 同款观测，供审计窗核查词表误伤；@Slf4j）
        if (sanitized.length() * 10 < composed.length() * 9) {
            log.warn("[ItineraryPromptGuard] 消毒收缩超 10%: before={}, after={}",
                    composed.length(), sanitized.length());
        }
        return UserFence.wrap(true, sanitized);
    }
}
