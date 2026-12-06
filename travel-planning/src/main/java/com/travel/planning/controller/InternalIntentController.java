package com.travel.planning.controller;

/** CX-B2（CX-J2 评测直打面）：意图分类内部直打端点——只做分类（规则+可选 LLM 兜底）不跑回合。
 *  内部令牌保护（控制器内 requireValid，同 InternalChatSupportController 判例）+ 开关（默认关）。
 *  JWT 排除面=/api/v1/internal/**（PL WebConfig，恰一新增端点=CX-B2）；评测直打不落 trace、不落库。 */
@org.springframework.web.bind.annotation.RestController
@org.springframework.web.bind.annotation.RequestMapping("/api/v1/internal")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "travel.chat.intent-eval", name = "endpoint-enabled", havingValue = "true")
public class InternalIntentController {

    private final com.travel.domain.pipeline.ChatIntentStep intentStep;
    private final com.travel.common.web.support.InternalTokenSupport internalTokenSupport;

    public InternalIntentController(com.travel.domain.pipeline.ChatIntentStep intentStep,
                                    com.travel.common.web.support.InternalTokenSupport internalTokenSupport) {
        this.intentStep = intentStep;
        this.internalTokenSupport = internalTokenSupport;
    }

    @org.springframework.web.bind.annotation.PostMapping("/intent/classify")
    public com.travel.common.result.R<java.util.Map<String, Object>> classify(
            @org.springframework.web.bind.annotation.RequestBody java.util.Map<String, String> body,
            @org.springframework.web.bind.annotation.RequestHeader(
                    value = com.travel.common.config.GrayFlags.HEADER_INTERNAL_TOKEN,
                    required = false) String token) {
        internalTokenSupport.requireValid(token);
        String text = body == null ? null : body.get("text");
        if (text == null || text.isBlank()) {
            throw new com.travel.common.exception.BusinessException(
                    com.travel.common.exception.ErrorCode.PARAM_INVALID);
        }
        com.travel.common.config.ChatIntent intent = intentStep.classify("intent-eval", 0L, text);   // 已核实：三参签名；枚举位于 travel-common
        return com.travel.common.result.R.ok(java.util.Map.of("intent", String.valueOf(intent)));
    }
}
