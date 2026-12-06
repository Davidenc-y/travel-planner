package com.travel.knowledge.controller;

import com.agentic.framework.structquery.spring.StructQueryProperties;
import com.agentic.framework.structquery.exec.QueryAuditPort;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.result.R;
import com.travel.knowledge.structquery.StructQueryNlFacade;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * CV-C8（op3）：结构化查询内部端点（POST /api/v1/structquery/query；**鉴权面=既有
 * InternalTokenInterceptor 组**——CV-F6 锁面下 POST 非 GET-attractions 豁免路径=内部令牌
 * 必配，本端点零新增鉴权代码）。engine enabled=false 时整类不注册（@ConditionalOnProperty
 * 同键休眠语义）。
 */
@RestController
@RequestMapping("/api/v1/structquery")
@ConditionalOnProperty(prefix = StructQueryProperties.PREFIX, name = "enabled",
        havingValue = "true", matchIfMissing = false)
public class StructQueryQueryController {

    /** 请求体（hints 透传翻译器 {{hints}} 面；userId=限流/审计主体；requestId=追踪键）。 */
    public record QueryRequestBody(String question, Map<String, Object> hints,
                                   String userId, String requestId) {
    }

    private final StructQueryNlFacade facade;

    public StructQueryQueryController(StructQueryNlFacade facade) {
        this.facade = facade;
    }

    @PostMapping("/query")
    public R<StructQueryNlFacade.StructQueryAnswer> query(@RequestBody QueryRequestBody body) {
        if (body == null || body.question() == null || body.question().isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "question 不能为空");
        }
        return R.ok(facade.ask(body.question(),
                body.hints() == null ? Map.of() : body.hints(),
                body.userId(), body.requestId()));
    }

    /** CW-C5a：确定性 Spec 直入端点（跳过 NL；内部令牌拦截面自动覆盖）。 */
    public record ExecuteRequestBody(com.agentic.framework.structquery.model.StructQuerySpec spec,
                                     String entity, String requestId,
                                     String userId) {
    }

    @PostMapping("/execute")
    public R<StructQueryNlFacade.StructQueryAnswer> execute(@RequestBody ExecuteRequestBody body) {
        if (body == null || body.spec() == null) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "spec 不能为空");
        }
        // CX-C5：entity 可指定（缺省 attraction；不再硬编码）
        String entity = body.entity() == null || body.entity().isBlank() ? "attraction" : body.entity();
        return R.ok(facade.executeSpec(body.spec(), entity, body.userId(), body.requestId()));
    }
}
