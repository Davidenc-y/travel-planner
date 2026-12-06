package com.travel.domain.config;

import com.travel.domain.workflow.ContextEnrichmentPort;
import com.travel.domain.workflow.ArtifactConflictPort;
import com.travel.domain.workflow.ArtifactSyncPort;
import com.agentic.framework.core.content.GuardProperties; // BZ-1b: migrated, bean via GuardDomainConfig
import com.agentic.framework.stream.config.AgenticStreamProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * M16-4：聊天域装配清单（启动期打印）。
 *
 * <p>双进程（planning 8081 / webflux 8083）加载同一 chat-domain，但可选 Port
 * （版本回写/冲突观测/天气）与灰度开关的生效情况此前只能靠读代码推导。本组件在
 * {@link ApplicationReadyEvent} 打印一份装配清单：流式开关、Supervisor 灰度开关、
 * 三个中立 Port 的装配与否、guard 词表规模——使「本进程启用了什么」一目了然
 * （评审 A1/任务 4 方向七的最小落地）。</p>
 */
@Slf4j
@Component
public class ChatAssemblyReport implements ApplicationListener<ApplicationReadyEvent> {

    private final AgenticStreamProperties chatStreamProps;
    private final GuardProperties guardProperties;
    private final ObjectProvider<ArtifactSyncPort> versionPort;
    private final ObjectProvider<ArtifactConflictPort> conflictPort;
    private final ObjectProvider<ContextEnrichmentPort> weatherPort;
    private final boolean conflictObserveEnabled;
    private final boolean writebackEnabled;
    private final boolean dispatchDedupEnabled;
    /** R7（BO-2a）：业务侧开关归业务载体（禁入框架镜像，红线㊱）；双读缺省 false=M6-18 原缺省。 */
    private final boolean planningGraphStreamEnabled;
    /** CP-C2：并行派发键（travel.chat.supervisor.parallel-dispatch.enabled，缺省 false=守卫全压缩）。 */
    private final boolean parallelDispatchEnabled;

    public ChatAssemblyReport(AgenticStreamProperties chatStreamProps,
                              GuardProperties guardProperties,
                              ObjectProvider<ArtifactSyncPort> versionPort,
                              ObjectProvider<ArtifactConflictPort> conflictPort,
                              ObjectProvider<ContextEnrichmentPort> weatherPort,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${travel.chat.supervisor.conflict-observe.enabled:true}") boolean conflictObserveEnabled,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${travel.chat.supervisor.itinerary-writeback.enabled:true}") boolean writebackEnabled,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${travel.chat.supervisor.dispatch-dedup.enabled:false}") boolean dispatchDedupEnabled,
                              // CX-A2：直读业务键（原读 bridge 投影出的 agentic 形态=伪框架键）
                              @org.springframework.beans.factory.annotation.Value(
                                      "${travel.chat.planning-graph-stream:false}") boolean planningGraphStreamEnabled,
                              @org.springframework.beans.factory.annotation.Value(
                                      "${travel.chat.supervisor.parallel-dispatch.enabled:false}") boolean parallelDispatchEnabled) {
        this.chatStreamProps = chatStreamProps;
        this.guardProperties = guardProperties;
        this.versionPort = versionPort;
        this.conflictPort = conflictPort;
        this.weatherPort = weatherPort;
        this.conflictObserveEnabled = conflictObserveEnabled;
        this.writebackEnabled = writebackEnabled;
        this.dispatchDedupEnabled = dispatchDedupEnabled;
        this.planningGraphStreamEnabled = planningGraphStreamEnabled;
        this.parallelDispatchEnabled = parallelDispatchEnabled;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        log.info("[ChatAssembly] {}", buildReport(
                chatStreamProps.isEnabled(),
                planningGraphStreamEnabled,
                writebackEnabled,
                conflictObserveEnabled,
                dispatchDedupEnabled,
                versionPort.getIfAvailable() != null,
                conflictPort.getIfAvailable() != null,
                weatherPort.getIfAvailable() != null,
                guardProperties.isEnabled(),
                guardProperties.getPromptInjection().getBlockKeywords() == null
                        ? 0 : guardProperties.getPromptInjection().getBlockKeywords().size(),
                guardProperties.getToxicity().isEnabled(),
                // CV-I2①：族聚合计数（CT-E2① 族键 Map 单源；blockKeywords 骨架字段随本拍退役）
                guardProperties.getToxicity().getFamilies() == null ? 0
                        : guardProperties.getToxicity().getFamilies().values().stream()
                                .mapToInt(java.util.List::size).sum(),
                parallelDispatchEnabled));
        // CP-C2：双真披露（一行，纯断言零行为）；audit2（CR 审计段）文案同步——CR-A8 后
        // 流式确定性优先相已复用 dispatchGraph 并行管线（E-185 同源），原"流式保持串行"表述失实
        String disclosure = serialDisclosure(chatStreamProps.isEnabled(),
                planningGraphStreamEnabled, parallelDispatchEnabled);
        if (disclosure != null) {
            log.warn("[ChatAssembly] {}", disclosure);
        }
    }

    /** CP-C2：流式串行披露谓词（纯函数可测）——stream+graphStream+parallelDispatch 三真
     * 时返回披露文案；否则 null。audit2：文案更新为 CR-A8 后事实——流式确定性相=并行
     * （dispatchGraph 同源管线），vendor Flux 回退层=串行（M20-2 守卫保留）。 */
    static String serialDisclosure(boolean streamEnabled, boolean graphStreamEnabled,
                                   boolean parallelDispatchEnabled) {
        if (streamEnabled && graphStreamEnabled && parallelDispatchEnabled) {
            return "streaming serial disclosure: graphStream=on + parallelDispatchEnabled=on 双真——"
                    + "CR-A8 后流式确定性优先相已走 dispatchGraph 并行管线（E-185 同源），"
                    + "仅 vendor Flux 回退层保持串行（M20-2 守卫保留作恢复通道）";
        }
        return null;
    }

    /** 纯函数化组装（便于单测）；present=true 表示该 Port 在本进程有实现 Bean。 */
    static String buildReport(boolean streamEnabled, boolean graphStreamEnabled,
                              boolean writebackEnabled, boolean conflictObserveEnabled,
                              boolean dispatchDedupEnabled,
                              boolean versionPortPresent, boolean conflictPortPresent,
                              boolean weatherPortPresent,
                              boolean guardEnabled, int guardBlockKeywords,
                              boolean toxicityEnabled, int toxicityBlockKeywords,
                              boolean parallelDispatchEnabled) {
        return ("stream=" + on(streamEnabled)
                + " graphStream=" + on(graphStreamEnabled)
                + " writeback=" + on(writebackEnabled) + "(port=" + present(versionPortPresent) + ")"
                + " conflictObserve=" + on(conflictObserveEnabled) + "(port=" + present(conflictPortPresent) + ")"
                + " dispatchDedup=" + on(dispatchDedupEnabled)
                + " weatherPort=" + present(weatherPortPresent)
                + " guard=" + on(guardEnabled) + "(blockKeywords=" + guardBlockKeywords
                + " toxicity=" + on(toxicityEnabled) + "(" + toxicityBlockKeywords + "))"
                + " parallelDispatchEnabled=" + on(parallelDispatchEnabled));
    }

    private static String on(boolean b) {
        return b ? "on" : "off";
    }

    private static String present(boolean b) {
        return b ? "bean" : "absent";
    }
}
