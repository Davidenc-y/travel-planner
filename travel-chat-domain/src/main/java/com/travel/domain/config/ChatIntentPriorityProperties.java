package com.travel.domain.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;

/**
 * CV-G5 C3：意图规则优先级单源（travel.chat.intent-priority；原
 * ChatIntentClassifier.RULE_PRIORITY 码内序 retired）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.chat")
public class ChatIntentPriorityProperties {

    /** 优先级从高到低（ChatIntent 枚举名序）；缺键/空=启动失败。 */
    private List<String> intentPriority = new ArrayList<>();

    @PostConstruct
    void validate() {
        if (intentPriority == null || intentPriority.isEmpty()) {
            throw new IllegalStateException(
                    "travel.chat.intent-priority 未配置或为空（CV-G5 C3：码内优先级序 retired）");
        }
    }
}
