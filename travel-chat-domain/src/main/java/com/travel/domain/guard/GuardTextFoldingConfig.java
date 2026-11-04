package com.travel.domain.guard;

/** CK-D4：显式注册折叠链（业务 @Component 显式注册=库风格边界，非 autoconfig 构造器副作用；见 02 E2 划界）。 */
@org.springframework.stereotype.Component
public class GuardTextFoldingConfig {

    /** CK-D4：填充字符业务键（travel.guard.guard-text.filler-chars；缺省 ·*_-~.、。；置空=零剥离）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.guard.guard-text.filler-chars:·,*,_,-,~,.,、,。}")
    private java.util.List<String> fillerChars;

    @jakarta.annotation.PostConstruct
    void register() {
        com.agentic.framework.core.content.GuardTextNormalizer.registerFolders(
                java.util.List.of(new com.travel.common.content.TraditionalSimplifiedFolder()));
        com.agentic.framework.core.content.GuardTextNormalizer.setFillerChars(fillerChars);
    }
}
