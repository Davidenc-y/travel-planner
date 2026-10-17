package com.travel.knowledge.stream;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * M6-19：RAG 流式端点配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.knowledge.stream")
@Validated
public class RagStreamProperties {

    private boolean enabled = true;

    @Positive private long timeoutMs = 120_000;

    @Positive private long keepaliveMs = 15_000;

    @Positive private int chunkMaxChars = 16;
}
