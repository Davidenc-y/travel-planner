package com.travel.domain.memory;

import com.travel.domain.service.profile.TravelProfileService;

import com.travel.common.entity.profile.TravelProfile;
import com.travel.common.entity.profile.UserBehaviorProfile;
import com.travel.memory.anchor.SessionAnchorStore;
import com.agentic.framework.memory.knowledge.FactConsolidatorPort;
import com.agentic.framework.memory.knowledge.dto.ConsensusEntry;
import com.travel.domain.memory.SessionFactConsolidator;
import com.travel.memory.longterm.behavior.BehaviorProfileService;
import com.agentic.framework.memory.shortterm.SessionMemoryPort;
import com.travel.memory.facade.MemoryFacade;
import com.agentic.framework.memory.core.MemorySlot;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * B3.3：{@link MemoryFacade} 默认委托实现——零行为变更的接口深化（不改任何调用方，
 * 现阶段零注入消费方；调用点切换经人工确认后留待后续批次）。
 *
 * <p>委托既有实现类：anchor 级 {@link SessionAnchorStore#getAnchors}、
 * longterm 级 {@link TravelProfileService#getOrCreate}（R7-memory-mapping
 * 标注的只读主入口）；MI-3 增补：shortterm 级读入口 {@link SessionMemoryPort#getSummaryOrEmpty}、
 * knowledge 级 facts 触发入口 {@link SessionFactConsolidator#consolidate}（门面覆盖面 2→4）。</p>
 *
 * <p>R7 阶段二收编（MM-1a.1）：按 R7-memory-mapping §汇总表建议清单扩至全量门面方法，
 * 全部纯委托既有实现类公共入口（零逻辑、零命名/日志变更）；新增注入
 * {@link BehaviorProfileService}（无接口类直注，映射表附注 3：无接口适配成本）。</p>
 */
@Slf4j
@Component
public class DefaultMemoryFacade implements MemoryFacade {

    private final SessionAnchorStore sessionAnchorStore;
    private final TravelProfileService travelProfileService;
    private final SessionMemoryPort sessionMemoryPort;
    /** RK-11/D-2：类型改 Port（实现仍为 SessionFactConsolidator，@RequiredArgsConstructor 按类型注入） */
    private final FactConsolidatorPort sessionFactConsolidator;
    private final BehaviorProfileService behaviorProfileService;
    /** BG-9（E-72 两步法）：Spring Map 注入（key=beanName）后按 MemorySlot.slotName() re-key 的槽位收集点位（原 beanName 键空间退位；BF-8 起零消费面，键空间规范化为后续消费预留） */
    private final Map<String, MemorySlot> memorySlots;

    /**
     * BG-9（E-72 两步法）：显式构造器承接 re-key——Spring Map 注入（key=beanName）后按
     * MemorySlot.slotName()（profile.preference 等业务键）重建槽位索引（重复槽名 warn 保留先到）。
     * 构造器收口等价方案 @PostConstruct 形态（直构单测路径不触发——r9/r10/r11 同披露）。
     * 本字段 BF-8 起零消费面：re-key 仅规范键空间，零行为变化。
     */
    public DefaultMemoryFacade(SessionAnchorStore sessionAnchorStore,
                               TravelProfileService travelProfileService,
                               SessionMemoryPort sessionMemoryPort,
                               FactConsolidatorPort sessionFactConsolidator,
                               BehaviorProfileService behaviorProfileService,
                               Map<String, MemorySlot> memorySlotsByBeanName) {
        this.sessionAnchorStore = sessionAnchorStore;
        this.travelProfileService = travelProfileService;
        this.sessionMemoryPort = sessionMemoryPort;
        this.sessionFactConsolidator = sessionFactConsolidator;
        this.behaviorProfileService = behaviorProfileService;
        Map<String, MemorySlot> byName = new LinkedHashMap<>();
        (memorySlotsByBeanName == null ? Map.<String, MemorySlot>of() : memorySlotsByBeanName)
                .forEach((beanName, slot) -> {
                    if (byName.putIfAbsent(slot.slotName(), slot) != null) {
                        log.warn("[MemoryFacade] 槽名 '{}' (bean={}) 重复注册，保留先到实现", slot.slotName(), beanName);
                    }
                });
        this.memorySlots = byName;
    }

    @Override
    public List<Long> getAnchors(String sessionId) {
        return sessionAnchorStore.getAnchors(sessionId);
    }

    @Override
    public TravelProfile getOrCreateProfile(Long userId) {
        return travelProfileService.getOrCreate(userId);
    }

    @Override
    public String getSummary(String sessionId) {
        return sessionMemoryPort.getSummaryOrEmpty(sessionId);
    }

    @Override
    public List<ConsensusEntry> consolidateFacts(List<Map<String, Object>> hits) {
        return sessionFactConsolidator.consolidate(hits);
    }

    @Override
    public void beginRequest() {
        sessionMemoryPort.beginRequest();
    }

    @Override
    public void endRequest() {
        sessionMemoryPort.endRequest();
    }

    @Override
    public String composeHistory(String sessionId, int maxTurns) {
        return sessionMemoryPort.composeHistoryContext(sessionId, maxTurns);
    }

    @Override
    public void summarizeAsync(String sessionId) {
        sessionMemoryPort.summarizeAsync(sessionId);
    }

    @Override
    public boolean finalizeSummary(String sessionId) {
        return sessionMemoryPort.finalizeSummary(sessionId);
    }

    @Override
    public String composeRecentWindow(String sessionId, int turns) {
        return sessionMemoryPort.composeRecentWindow(sessionId, turns);
    }

    @Override
    public int countUserTurns(String sessionId) {
        return sessionMemoryPort.countUserTurns(sessionId);
    }

    @Override
    public int totalHistoryTokens(String sessionId) {
        return sessionMemoryPort.totalHistoryTokens(sessionId);
    }

    @Override
    public int estimateTokens(String text) {
        return sessionMemoryPort.estimateTokens(text);
    }

    @Override
    public String truncateByTokens(String text, int maxTokens) {
        return sessionMemoryPort.truncateByTokens(text, maxTokens);
    }

    @Override
    public TravelProfile updateProfile(Long userId, String preferredDestinations, String preferredInterests,
                                       String budgetRange, String travelStyle, String consumeLevel) {
        return travelProfileService.update(userId, preferredDestinations, preferredInterests,
                budgetRange, travelStyle, consumeLevel);
    }

    @Override
    public void recordTrip(Long userId, String destination, String interests, String title,
                           BigDecimal budget, String party) {
        travelProfileService.recordTrip(userId, destination, interests, title, budget, party);
    }

    @Override
    public Optional<UserBehaviorProfile> getBehavior(Long userId) {
        return behaviorProfileService.getBehavior(userId);
    }

    @Override
    public void recomputeBehaviorIfEnabled(Long userId) {
        behaviorProfileService.recomputeIfEnabled(userId);
    }

    @Override
    public List<Long> replaceAnchors(Long userId, String sessionId, List<Long> requested) {
        return sessionAnchorStore.replaceAnchors(userId, sessionId, requested);
    }

    @Override
    public String renderAnchorSection(Long userId, List<Long> anchorIds) {
        return sessionAnchorStore.renderSection(userId, anchorIds);
    }

    @Override
    public String renderFacts(List<ConsensusEntry> entries) {
        return sessionFactConsolidator.render(entries);
    }
}
