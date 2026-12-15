package com.travel.domain.config;

import com.agentic.framework.core.content.PromptEchoFilter;
import com.travel.domain.agent.render.SupervisorResponseSupport;
import com.travel.memory.prompt.PromptTemplates;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

import java.util.List;

/** CY-A2：子代理指令指纹安装——四个子代理的指令文本首行作回显指纹（指令模板变更后自动跟随）。 */
@Component
public class SectionGuardInstaller implements SmartInitializingSingleton {

    private final PromptTemplates promptTemplates;

    public SectionGuardInstaller(PromptTemplates promptTemplates) {
        this.promptTemplates = promptTemplates;
    }

    @Override
    public void afterSingletonsInstantiated() {
        SupervisorResponseSupport.installPromptEchoFilter(PromptEchoFilter.of(List.of(
                promptTemplates.agentPreferenceInstruction(),
                promptTemplates.agentAttractionInstruction(),
                promptTemplates.agentRouteInstruction(),
                promptTemplates.agentBudgetInstruction()), 12));
    }
}
