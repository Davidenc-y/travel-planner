package com.travel.planning.service.itinerary;


import com.travel.planning.service.ItineraryDetailCache;
import com.travel.planning.service.itinerary.ItineraryGenerationOrchestrator;
import com.travel.planning.service.itinerary.ItineraryGraphExecutor;
import com.travel.planning.service.itinerary.ItineraryPersistenceService;
import com.travel.planning.service.itinerary.ItineraryResumeCoordinator;
import com.travel.planning.service.export.ItineraryVersionService;
import com.travel.planning.service.export.MindmapGenerator;

import com.travel.planning.service.itinerary.ItineraryService;

import com.travel.planning.service.itinerary.ItinerarySliceWriter;

import com.travel.planning.service.itinerary.ItineraryDtoAssembler;

import com.travel.planning.service.itinerary.ItineraryCoordinateDecorator;

import com.travel.common.dto.ItineraryGenerateRequestDTO;
import com.travel.common.dto.ItineraryResponseDTO;
import com.travel.common.entity.itinerary.Itinerary;
import com.travel.common.entity.itinerary.ItineraryVersion;
import com.travel.planning.repository.ItineraryVersionMapper;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.travel.common.exception.ItineraryGenerationException;
import com.travel.common.result.PageResult;
import com.travel.common.util.JsonUtils;

import com.travel.domain.memory.SessionContextChunker;
import com.travel.domain.memory.SessionKnowledgeWriter;
import com.travel.domain.memory.longterm.ProfileContextAssembler;
import com.travel.memory.prompt.PromptTemplates;
import com.travel.planning.repository.ItineraryMapper;
import com.travel.planning.workflow.ItineraryStateMachineProperties;
import com.travel.planning.workflow.ItineraryTaskSnapshotPort;
import com.travel.planning.workflow.TravelWorkflowBuilder;
import com.agentic.framework.gateway.core.GatewayException;
import com.agentic.framework.gateway.core.ModelRegistry;
import com.agentic.framework.core.context.ModelRoutingContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 行程服务入口（M2-2 增强版，M10-1c 编排拆分后收口）。
 *
 * <p>仅保留：模型校验 + ModelRoutingContext 包装、generate/resume 门面、查询/删除，
 * 以及为既有测试保留的静态兼容委托。生成编排见
 * {@link ItineraryGenerationOrchestrator}，续跑见 {@link ItineraryResumeCoordinator}。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItineraryServiceImpl implements ItineraryService {

    private final ItineraryMapper itineraryMapper;
    private final TravelWorkflowBuilder workflowBuilder;
    private final MindmapGenerator mindmapGenerator;
    private final ProfileContextAssembler profileContextAssembler;
    private final SessionContextChunker sessionContextChunker;
    private final SessionKnowledgeWriter sessionKnowledgeWriter;
    /** HC-3：详情读缓存（可选注入；未注入/停用时全部降级为原库读路径） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ItineraryDetailCache detailCache;
    /** CE-C2（D3）：锚定删除联动（travel-memory SessionAnchorStore；字段注入+包级 setter=
     * R5 判例 @RequiredArgsConstructor 禁加 final 字段；生产 @Autowired 缺 bean 启动即断） */
    @org.springframework.beans.factory.annotation.Autowired
    private com.travel.memory.anchor.SessionAnchorStore sessionAnchorStore;

    void setSessionAnchorStore(com.travel.memory.anchor.SessionAnchorStore s) {
        this.sessionAnchorStore = s;
    }
    private final PromptTemplates promptTemplates;
    private final ItineraryPersistenceService persistenceService;
    private final ItineraryTaskSnapshotPort snapshotPort;
    private final ItineraryStateMachineProperties stateMachineProps;
    private final ModelRegistry modelRegistry;

    // M14-1a：拆分五件套 + 坐标装饰器改为 Spring 构造注入（删除 setter/懒加载兜底）
    private final ItineraryDtoAssembler dtoAssembler;
    private final ItinerarySliceWriter sliceWriter;
    private final ItineraryResumeCoordinator resumeCoordinator;
    private final ItineraryGraphExecutor graphExecutor;
    private final ItineraryGenerationOrchestrator generationOrchestrator;
    private final ItineraryCoordinateDecorator coordinateDecorator;
    /** BX-1h（G-2）：删除行程时级联清理版本快照（BaseMapper.delete(Wrapper)） */
    private final ItineraryVersionMapper itineraryVersionMapper;

    /**
     * 生成行程（编排已下沉 {@link ItineraryGenerationOrchestrator}）。
     */
    public ItineraryResponseDTO generate(ItineraryGenerateRequestDTO req, Long userId) {
        validateModel(req.getModel());
        // T-1（缺口③）：表单显式目的地不经 ChatRoutingStep，同点嵌套注入 DestinationContext
        //（行程图执行器同点读取写入 metadata，attraction_search 工具城市约束同样生效）
        return ModelRoutingContext.runWith(req.getModel(),
                () -> com.travel.domain.agent.support.DestinationContext.runWith(
                        req.getDestination(),
                        () -> generationOrchestrator.generate(req, userId)));
    }

    /**
     * 断点续跑（语义下沉 {@link ItineraryResumeCoordinator}）。
     */
    public ItineraryResponseDTO resume(Long id, Long userId) {
        return ModelRoutingContext.runWith(null,
                () -> resumeCoordinator.resume(id, userId));
    }

    /**
     * 查询行程详情（M21-2 SEC-02-01 止血：增加归属校验——非本人行程 40306，
     * 与 ItineraryVersionService.requireOwner 同语义）。
     */
    public ItineraryResponseDTO getById(Long id, Long userId) {
        // HC-3：详情读缓存——命中且归属匹配时零 DB 直返；未命中走原路径并回写（TTL 10min）。
        // 归属校验语义不变：命中但非本人 → 落回原库路径抛 40401/40306。
        ItineraryDetailCache.CachedDetail cached = detailCache == null ? null : detailCache.get(id);
        if (cached != null && cached.dto() == null) {
            // BB-4：空值缓存命中（60s 窗口内确认不存在）——跳过 DB 直接 40401（穿透防护）
            throw new BusinessException(ErrorCode.NOT_FOUND, "行程不存在: " + id);
        }
        if (cached != null && userId.equals(cached.ownerId())) {
            return cached.dto();
        }
        Itinerary entity = itineraryMapper.selectById(id);
        if (entity == null) {
            // BB-4：DB 确认不存在→登记空值缓存（60s 窗口内同 ID 重复请求跳过 DB）
            if (detailCache != null) {
                detailCache.putEmpty(id);
            }
            // M22-3：缺失统一 40401（原 ItineraryGenerationException 被兜底为 50001，
            // 与 delete 语义不一致；前端 getErrorMessage 走后端 message，天然兼容）
            throw new BusinessException(ErrorCode.NOT_FOUND, "行程不存在: " + id);
        }
        if (!userId.equals(entity.getUserId())) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.SESSION_ACCESS_DENIED.code(), "无权访问该行程");
        }
        ensureMindmap(entity);
        ItineraryResponseDTO dto = toResponseDTO(entity);
        // M12-5：坐标装饰只保留在详情/地图路径（列表页不再按城市回查坐标）
        coordinateDecorator.decorate(dto);
        if (detailCache != null) {
            // HC-3：回写缓存（写点主动失效见 ItineraryController 四写端点；TTL 10min 兜底）
            detailCache.put(id, dto, entity.getUserId());
        }
        return dto;
    }

    /** M15-3：历史/聊天写入缺少 mindmap 时，读取详情惰性确定性补齐并持久化。 */
    private void ensureMindmap(Itinerary entity) {
        if (entity == null || entity.getContent() == null || entity.getContent().isBlank()
                || entity.getMindmapData() != null && !entity.getMindmapData().isBlank()) {
            return;
        }
        try {
            var mindmap = mindmapGenerator.generate(
                    entity.getTitle() == null || entity.getTitle().isBlank()
                            ? entity.getDestination() + entity.getDays() + "日游"
                            : entity.getTitle(),
                    entity.getDestination(),
                    entity.getDays(),
                    entity.getBudget() != null ? entity.getBudget().toPlainString() : null,
                    entity.getContent());
            if (mindmap == null) {
                return;
            }
            String json = JsonUtils.toJson(mindmap);
            entity.setMindmapData(json);
            Itinerary patch = new Itinerary();
            patch.setId(entity.getId());
            patch.setMindmapData(json);
            itineraryMapper.updateById(patch);
            log.info("[ItineraryMindmap] 读取详情惰性补齐思维导图: id={}", entity.getId());
        } catch (Exception e) {
            log.warn("[ItineraryMindmap] 惰性补齐失败（保留 null）: id={}, error={}",
                    entity.getId(), e.getMessage());
        }
    }

    /** 分页查询用户行程 */
    public PageResult<ItineraryResponseDTO> listByUserId(Long userId, int page, int size) {
        // CV-F7a（op2）：size 钳 ≤100（防大页拖库）
        size = Math.min(size, 100);
        int offset = (page - 1) * size;
        List<Itinerary> list = itineraryMapper.findByUserId(userId, offset, size);
        long total = itineraryMapper.countByUserId(userId);
        return PageResult.of(list.stream().map(this::toResponseDTO).toList(), total, page, size);
    }

    /** 删除行程（M21-2 SEC-02-01 止血：归属校验——不存在 40401，非本人 40306）；
     * CE-C2（D3 声明清理面）：@Transactional 使删除/级联快照/锚定联动三写原子。 */
    @org.springframework.transaction.annotation.Transactional
    public void delete(Long id, Long userId) {
        Itinerary entity = itineraryMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "行程不存在: " + id);
        }
        if (!userId.equals(entity.getUserId())) {
            throw new BusinessException(com.travel.common.exception.ErrorCode.SESSION_ACCESS_DENIED.code(), "无权访问该行程");
        }
        itineraryMapper.deleteById(id);
        // BX-1h（G-2）：级联删除版本快照——孤儿快照（行程已删、t_itinerary_version 仍引用
        // 已删 id）会污染版本历史查询面
        int removed = itineraryVersionMapper.delete(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ItineraryVersion>()
                        .eq(ItineraryVersion::getItineraryId, id));
        // CE-C2（D3）：锚定联动清理——该用户全部会话的 anchored_itinerary_ids 经 Jackson
        // 精确解析剔除本行程（禁字符串 contains：id=1 不误中 11），空集写 null（列 NULLABLE）；
        // 消费侧读时自愈（replaceAnchors 过滤面）仍兜底。null 容忍=手工构造测试面（生产
        // @Autowired 缺 bean 启动即断，不会走到 null）。
        int anchorsCleaned = sessionAnchorStore == null ? 0
                : sessionAnchorStore.removeItineraryFromUserAnchors(userId, id);
        // CY-B5b：删除行程级联清任务快照（快照表 task_id=行程 id；失败不回滚——孤儿快照仅占存储）
        int taskSnapshotsRemoved = 0;
        try {
            taskSnapshotsRemoved = snapshotPort.deleteByTask(id);
        } catch (Exception snapshotFailure) {
            log.warn("[ItineraryDelete] 任务快照级联清理失败（不回滚）: id={}, err={}",
                    id, snapshotFailure.getMessage());
        }
        log.info("行程删除: id={}, userId={}, versionSnapshotsRemoved={}, anchoredSessionsCleaned={}, taskSnapshotsRemoved={}",
                id, userId, removed, anchorsCleaned, taskSnapshotsRemoved);
        cleanupItinerarySlicesAfterCommit(userId, id, entity);
    }

    /**
     * CN-B3b：删除联动切片清理（best-effort，M8-9 口径）——锚定清理后登记，事务提交后执行；
     * 会话集=findSessionsAnchoring（锚定本行程的全部会话）∪ entity.sessionId（创建会话），
     * 逐会话清 itin:{id}: 与 itin:x: 双前缀（SessionKnowledgeWriter.deleteBySeqPrefix，
     * ItinerarySliceWriter M8-9 同款形态）；失败仅 WARN 不回滚删除。
     */
    private void cleanupItinerarySlicesAfterCommit(Long userId, Long id, Itinerary entity) {
        java.util.Set<String> sids = new java.util.LinkedHashSet<>();
        if (entity.getSessionId() != null && !entity.getSessionId().isBlank()) {
            sids.add(entity.getSessionId());
        }
        if (sessionAnchorStore != null) {
            sids.addAll(sessionAnchorStore.findSessionsAnchoring(userId, id));
        }
        if (sids.isEmpty()) {
            return;
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override
                                public void afterCommit() {
                                    cleanupItinerarySlices(sids, id);
                                }
                            });
        } else {
            cleanupItinerarySlices(sids, id);
        }
    }

    /** CN-B3b：逐会话双前缀切片清理（best-effort，失败仅 WARN）。 */
    private void cleanupItinerarySlices(java.util.Set<String> sids, Long id) {
        for (String sid : sids) {
            for (String prefix : new String[]{"itin:" + id + ":", "itin:x:"}) {
                try {
                    sessionKnowledgeWriter.deleteBySeqPrefix(sid, prefix);
                } catch (Exception e) {
                    log.warn("[ItineraryDelete] 切片前缀清理失败（best-effort）: sid={}, prefix={}, error={}",
                            sid, prefix, e.getMessage());
                }
            }
        }
        log.info("[ItineraryDelete] 切片清理完成: id={}, sessions={}", id, sids.size());
    }

    /**
     * M25（E5）：分享只读读取——凭有效签名 token 授权（无用户校验；
     * DTO 不含用户字段天然脱敏）。不做坐标装饰（分享页无地图）。
     */
    public ItineraryResponseDTO getByIdForShare(Long id) {
        Itinerary entity = itineraryMapper.selectById(id);
        if (entity == null) {
            throw new com.travel.common.exception.BusinessException(ErrorCode.NOT_FOUND, "行程不存在: " + id);
        }
        return toResponseDTO(entity);
    }

    /** M26-F2：按 session_id 查行程 id 列表（webflux 内部桥：suggestion 资格判定）。 */
    public java.util.List<Long> findSessionItineraryIds(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return java.util.List.of();
        }
        return itineraryMapper.selectList(ItineraryQueryWrapper.itinerary()
                        .sessionId(sessionId).selectId().build())
                .stream().map(Itinerary::getId).toList();
    }

    /** M7 D6：未知/禁用/不可选模型 → 40005，不静默回退。 */
    private void validateModel(String model) {
        if (model == null || model.isBlank()) {
            return;
        }
        try {
            modelRegistry.requireSelectable(model);
        } catch (GatewayException e) {
            throw new BusinessException(ErrorCode.MODEL_NOT_FOUND.code(),
                    ErrorCode.MODEL_NOT_FOUND.message() + ": " + model);
        }
    }

    // CI-D6：三个静态测试兼容 shim（resolveResumeFrom/sanitizeSnapshots/buildResumeMessage）已退役——
    // 测试引用迁 ItineraryResumeCoordinator 同名静态面（真宿主）。

    /** GENERATING 僵尸判定（供 DTO 可续标志） */
    private boolean isZombie(Itinerary task) {
        return resumeCoordinator.isZombie(task);
    }

    /** Entity → ResponseDTO */
    private ItineraryResponseDTO toResponseDTO(Itinerary entity) {
        ItineraryResponseDTO dto = dtoAssembler.toResponseDTO(entity, isResumable(entity));
        return dto;
    }

    /** M6-52：行程是否可断点续跑（与 resume 端点守卫同口径）。 */
    private boolean isResumable(Itinerary entity) {
        if (entity == null || entity.getStatus() == null) {
            return false;
        }
        String status = entity.getStatus();
        return "FAILED".equals(status)
                || ("GENERATING".equals(status) && isZombie(entity));
    }
}
