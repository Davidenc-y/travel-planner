package com.travel.common.config;

import com.travel.common.auth.PasswordPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** CX-A4（S-4）：口令策略装配（经 CommonMarker 锚点被各宿主扫描；开关默认 true=缺陷修复态，
 *  三关全关回退"仅长度"旧行为，§十五 矩阵在册）。审计修正：「不含用户名」补独立开关
 *  （原规则无条件生效，前两关全关也回不到旧行为）。 */
@Configuration
public class PasswordPolicyConfig {

    @Bean
    @ConditionalOnMissingBean
    public PasswordPolicy passwordPolicy(
            @Value("${travel.auth.password.reject-common:true}") boolean rejectCommon,
            @Value("${travel.auth.password.require-letter-digit:true}") boolean requireLetterDigit,
            @Value("${travel.auth.password.reject-username:true}") boolean rejectUsername) {
        return new PasswordPolicy(rejectCommon, requireLetterDigit, rejectUsername);
    }
}
