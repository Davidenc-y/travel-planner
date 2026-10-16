package com.travel.domain.guard;

import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 安全防护配置（F90/F91）：对应 yml {@code travel.guard.*} */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "travel.guard")
public class GuardProperties {

    /** 总开关；false → 全部防护关闭（回滚开关） */
    private boolean enabled = true;

    private PromptInjection promptInjection = new PromptInjection();

    @Valid
    private CircuitBreaker circuitBreaker = new CircuitBreaker();

    @Data
    public static class PromptInjection {
        private boolean enabled = true;
        private List<String> blockKeywords = new ArrayList<>();
        private List<String> warnKeywords = new ArrayList<>();
    }

    @Data
    public static class CircuitBreaker {
        @Min(1)
        private int failureThreshold = 3;
        private long windowMs = 60_000;
        @Min(1)
        private long openTimeoutMs = 15_000;
    }
}
