package com.travel.common.web.support;

import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * RK-16：X-Internal-Token fail-closed 校验单点（原 planning 两 controller 复制收敛）。
 *
 * <p>语义=被替换的 requireInternalToken/内联校验块逐字保持：服务端未配置（null/空白）、
 * 请求头缺失（null）或不匹配 → BusinessException(ErrorCode.UNAUTHORIZED, "内部调用凭证缺失或不匹配")。</p>
 *
 * <p>CT-D5b（可选派生面）：可选键 {@code travel.internal.token-derived:{serviceId}}
 * 存在且非空 → 该键值=本服务第二合法凭证（按服务派生；ops 计算配方=HMAC-SHA256(base,serviceId)
 * hex，见 payload 说明）；**双读兼容期=共享 token 与派生 token 均被接受**，键缺失/空白=
 * 回落共享 token 单一凭证（现状字节等价）。常量时间比较保持（MessageDigest.isEqual 双段）。</p>
 */
@Component
public class InternalTokenSupport {

    private final String token;
    private final String serviceId;
    private final Environment environment;

    @Autowired
    public InternalTokenSupport(@Value("${travel.internal.token:}") String token,
                                @Value("${spring.application.name:}") String serviceId,
                                Environment environment) {
        this.token = token;
        this.serviceId = serviceId;
        this.environment = environment;
    }

    /** 测试/直构形态（环境缺席=派生面禁用，回落共享 token 单一凭证）。 */
    public InternalTokenSupport(String token) {
        this(token, "", null);
    }

    /** CX-H2 op2：内部令牌启动校验——travel.internal.required=true 且 token 空 → ISE；
     *  required=false（缺省）且 token 空 → WARN（存在依赖内部令牌端点时提示配置）。 */
    @jakarta.annotation.PostConstruct
    void warnIfUnconfigured() {
        boolean required = environment != null
                && Boolean.parseBoolean(environment.getProperty("travel.internal.required", "false"));
        if (token == null || token.isBlank()) {
            if (required) {
                throw new IllegalStateException(
                        "travel.internal.required=true but travel.internal.token is blank");
            }
            org.slf4j.LoggerFactory.getLogger(InternalTokenSupport.class).warn(
                    "[InternalToken] travel.internal.token 未配置（内部端点凭证校验将恒拒）——"
                            + "如确无内部端点可忽略；required=true 会拒启");
        }
    }

    public void requireValid(String headerToken) {
        // CE-D4①：MessageDigest.isEqual 常量时间比较（等价性=匹配通过/缺失或不匹配 40101 逐字保持）
        boolean ok = matches(token, headerToken) || matches(derivedToken(), headerToken);
        if (!ok) {
            throw new BusinessException(ErrorCode.INTERNAL_TOKEN_INVALID);
        }
    }

    /** CT-D5b：派生凭证读取（键存在才启用；环境缺席/服务名空白/键空白=null=回落共享）。 */
    String derivedToken() {
        if (environment == null || serviceId == null || serviceId.isBlank()) {
            return null;
        }
        String derived = environment.getProperty("travel.internal.token-derived:" + serviceId);
        return derived == null || derived.isBlank() ? null : derived;
    }

    private static boolean matches(String expected, String headerToken) {
        return expected != null && !expected.isBlank()
                && headerToken != null
                && java.security.MessageDigest.isEqual(
                        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        headerToken.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
