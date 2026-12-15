package com.travel.domain.service.profile;

import com.travel.domain.service.chat.ChatService;


import com.travel.common.entity.profile.TravelProfile;
import com.travel.common.exception.BusinessException;
import com.travel.common.exception.ErrorCode;
import com.agentic.framework.lock.core.LockPort;
import com.agentic.framework.lock.annotation.LockStrategy;
import com.agentic.framework.lock.annotation.AgenticLock;
import com.travel.common.util.JsonUtils;
import com.agentic.framework.memory.config.LlmGovernor;
import com.travel.memory.longterm.ProfilePort;
import com.travel.memory.longterm.ProfileSlotPort;
import com.travel.memory.longterm.behavior.BehaviorProfileService;
import com.travel.memory.longterm.behavior.InferredStylePort;
import com.travel.memory.prompt.PromptTemplates;
import com.travel.domain.repository.TravelProfileMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 用户旅游画像服务
 *
 * <p>管理用户旅游偏好（常去目的地、兴趣、预算区间、出行风格），
 * 支持行程生成后自动更新画像。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Slf4j
@Service
public class TravelProfileServiceImpl implements TravelProfileService {

    /** CK-D2a：词表单源注入（optional=直构兼容；null=map 空→default COMFORT）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.common.config.ChatWordLists wordLists;

    /** 历史行程条目数超阈值触发 LLM 压缩（F64/B2） */
    private static final int HISTORY_COMPACT_THRESHOLD = 10;
    /** 历史行程压缩后文本长度上限 */
    private static final int HISTORY_COMPACT_MAX_CHARS = 200;
    /** B3-4/F72：偏好兴趣上限（确定性保存/工具/recordTrip 统一收口） */
    private static final int MAX_INTERESTS = 20;
    /** B3-4/F72：常去目的地上限（与 recordTrip 最近 10 个一致） */
    private static final int MAX_DESTINATIONS = 10;
    /** M3-22：跨实例乐观锁冲突重试上限（单实例内条带锁已串行化，冲突主要来自多实例） */
    private static final int OPTIMISTIC_RETRY_TIMES = 3;

    private final TravelProfileMapper profileMapper;
    private final ChatModel chatModel;
    // F75/B3-5：LLM 调用统一治理（画像压缩纳入并发许可）
    private final LlmGovernor llmGovernor;
    // M3-20：Prompt 模板外置（P1-17）
    private final PromptTemplates promptTemplates;
    // M17-2：行程完成后异步重算行为画像（compute-enabled 由服务内部自检）
    private final BehaviorProfileService behaviorProfileService;
    // X-7a/X-7b：画像锁端口（NoOp 默认=进程内串行语义等价；travel.lock.redisson.enabled=true
    // 时 RedissonLockPort @Primary 接管=跨实例分布式可重入）
    private final LockPort lockPort;

    // AC-1c（L16）：slot 聚合端口——optional setter 注入（AC-1a/AB-5c-1 先例，6 参构造零变动）；
    // E-33：travel.profile.slot-enabled 与 ChatService 同键（默认 false=关闭态零 DB 写）
    private ProfileSlotPort slotEnrichPort;

    @Value("${travel.profile.slot-enabled:false}")
    private boolean slotEnrichEnabled = false;

    @Autowired(required = false)
    void setSlotEnrichPort(ProfileSlotPort slotEnrichPort) {
        this.slotEnrichPort = slotEnrichPort;
    }

    /** CB-2b/E-134：统一消毒 Port（optional setter 注入=MemorySanitizerWiring @Bean；null=恒等，
     * 既有手工构造零破坏）——画像历史压缩 LLM 输入面（historyTrips 原文直达压缩模型）。 */
    private com.agentic.framework.core.content.ContentSanitizerPort contentSanitizerPort;

    @Autowired(required = false)
    void setContentSanitizerPort(com.agentic.framework.core.content.ContentSanitizerPort port) {
        this.contentSanitizerPort = port;
    }

    /** CB-2b：消毒面（Port 缺省=恒等；removal-only never-ADD）。 */
    private String sanitize(String text) {
        return contentSanitizerPort == null ? text : contentSanitizerPort.sanitizeNullable(text);
    }

    void setSlotEnrichEnabled(boolean slotEnrichEnabled) {
        this.slotEnrichEnabled = slotEnrichEnabled;
    }

    // M7-6：画像压缩为低频后台任务 → light 角色（压缩质量由校验与回退守护）
    public TravelProfileServiceImpl(TravelProfileMapper profileMapper,
                                @Qualifier("lightModel") ChatModel chatModel,
                                LlmGovernor llmGovernor,
                                PromptTemplates promptTemplates,
                                BehaviorProfileService behaviorProfileService,
                                LockPort lockPort) {
        this.profileMapper = profileMapper;
        this.chatModel = chatModel;
        this.llmGovernor = llmGovernor;
        this.promptTemplates = promptTemplates;
        this.behaviorProfileService = behaviorProfileService;
        this.lockPort = lockPort;
    }

    /**
     * 获取用户画像（不存在则创建空画像）
     */
    // BD-audit1（P0-① 裁决）：公共入口方法注解化迁移示范位——@AgenticLock SpEL 锁名 + FAIL_OPEN
    // （=原 executeWithLock 语义锚：NoOp 下字节等价；setnx/redisson 开启=无感升级，获锁失败照常执行）。
    // 其余 4 处（update/recordTrip/compactHistory/applyInferredStyle）保留编程式 LockPort 一等公民用法：
    // compactHistory 为私有+后台 lambda 自调用（AOP 不可达），其余为嵌套锁点（P0-④ 语义已裁定）——
    // 强行全量注解化需自代理重构=纯样式收益，按四问复审反模式纪律不迁。
    @AgenticLock(name = "profile:#{#userId}", strategy = LockStrategy.FAIL_OPEN)
    /** CX-F6（V-4）：画像重置——清列表/预算/风格/历史行程与摘要（保留行+乐观锁版本面），
     *  行为画像行删除联动；幂等（无行=零操作）。 */
    @Override
    public void reset(Long userId) {
        TravelProfile profile = profileMapper.findByUserId(userId);
        if (profile != null) {
            // 审计修正（2026-12-06）：显式置空——updateById 在 MyBatis-Plus 缺省 NOT_NULL 更新策略下
            // 会把 null 字段从 SET 里剔除，六个列实际清不掉而端点仍返回 reset=true
            profileMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<TravelProfile>()
                    .eq(TravelProfile::getUserId, userId)
                    .set(TravelProfile::getPreferredDestinations, null)
                    .set(TravelProfile::getPreferredInterests, null)
                    .set(TravelProfile::getBudgetRange, null)
                    .set(TravelProfile::getTravelStyle, null)
                    .set(TravelProfile::getHistoryTrips, null)
                    .set(TravelProfile::getHistorySummary, null)
                    // CY-D4 op b5：消费水平槽位一并置空（原链六列漏此列）
                    .set(TravelProfile::getConsumeLevel, null));
        }
        behaviorProfileService.deleteByUserId(userId);
    }

    public TravelProfile getByUserId(Long userId) {
        // F52：防御脏 userId，避免以 user_id=0 新建垃圾画像。
        if (userId == null || userId <= 0) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户未登录");
        }
        // F69/B3-3：读-改-写整段按 userId 串行化（可重入），避免并发写同一画像行 lost update
        // X-7b→BD-audit1：synchronized→LockPort→@AgenticLock（同一 LockPort 端口，注解化=门面糖）
        TravelProfile profile = profileMapper.findByUserId(userId);
        if (profile == null) {
            profile = new TravelProfile();
            profile.setUserId(userId);
            profile.setPreferredDestinations("[]");
            profile.setPreferredInterests("[]");
            profile.setBudgetRange("");
            profile.setTravelStyle("COMFORT");
            profile.setConsumeLevel("STANDARD");
            profile.setHistoryTrips("[]");
            profile.setTotalTrips(0);
            profileMapper.insert(profile);
            log.info("创建用户旅游画像: userId={}", userId);
        }
        return profile;
    }

    /**
     * ProfilePort 实现：委托 getByUserId（不存在则创建空画像）
     */
    @Override
    public TravelProfile getOrCreate(Long userId) {
        return getByUserId(userId);
    }

    /**
     * 更新用户画像
     */
    @Override
    public TravelProfile update(Long userId, String preferredDestinations,
                                String preferredInterests, String budgetRange,
                                String travelStyle) {
        return update(userId, preferredDestinations, preferredInterests,
                budgetRange, travelStyle, null);
    }

    /** M11-4：含消费水平的画像更新（旧 5 参调用委托，consumeLevel=null 不覆盖）。 */
    @Override
    public TravelProfile update(Long userId, String preferredDestinations,
                                String preferredInterests, String budgetRange,
                                String travelStyle, String consumeLevel) {
        // F69/B3-3：画像写入口 1（save_user_profile）按 userId 串行化
        // X-7b：synchronized→LockPort
        return lockPort.executeWithLock("profile:" + userId, () -> {
            for (int attempt = 0; ; attempt++) {
            TravelProfile profile = getByUserId(userId);
            applyProfileUpdate(profile, preferredDestinations, preferredInterests,
                    budgetRange, travelStyle, consumeLevel);
            // M17-1：写入来源观测
            profile.setUpdatedSource("update");
            // F53：显式刷新 updated_at（updateById 会把实体旧值写回，覆盖 DB ON UPDATE）
            profile.setUpdatedAt(LocalDateTime.now());
            if (profileMapper.updateById(profile) > 0) {
                return profile;
            }
            if (attempt >= OPTIMISTIC_RETRY_TIMES) {
                log.warn("画像更新乐观锁冲突重试耗尽: userId={}", userId);
                throw new BusinessException(ErrorCode.PROFILE_CONFLICT.code(),
                        ErrorCode.PROFILE_CONFLICT.message());
            }
            log.info("画像更新乐观锁冲突，重读重试: userId={}, attempt={}", userId, attempt + 1);
            }
        });
    }

    /**
     * M3-22：update() 的读-改-写变更应用（幂等：列表合并去重、标量覆盖为同一值）。
     */
    private void applyProfileUpdate(TravelProfile profile, String preferredDestinations,
                                    String preferredInterests, String budgetRange,
                                    String travelStyle, String consumeLevel) {
        // F70：字面量 "null"/空串视为"未提及"，避免 LLM 输出字符串 "null" 覆盖原值；
        //      列表字段改为"合并去重"而非整体替换（新增兴趣/目的地不丢失旧值）。
        if (isPresent(preferredInterests)) {
            profile.setPreferredInterests(
                    mergeJsonList(profile.getPreferredInterests(), preferredInterests, MAX_INTERESTS));
        }
        if (isPresent(preferredDestinations)) {
            profile.setPreferredDestinations(
                    mergeJsonList(profile.getPreferredDestinations(), preferredDestinations, MAX_DESTINATIONS));
        }
        if (isPresent(budgetRange)) {
            profile.setBudgetRange(budgetRange.trim());
        }
        if (isPresent(travelStyle)) {
            String style = travelStyle.trim();
            if (isValidTravelStyle(style)) {
                profile.setTravelStyle(style);
            } else {
                log.warn("忽略非法 travelStyle: {}", style);
            }
        }
        if (isPresent(consumeLevel)) {
            String level = consumeLevel.trim().toUpperCase();
            if (isValidConsumeLevel(level)) {
                profile.setConsumeLevel(level);
            } else {
                log.warn("忽略非法 consumeLevel: {}", consumeLevel);
            }
        }
    }

    /**
     * 行程生成后自动更新画像（添加目的地 + 兴趣 + 历史行程）
     *
     * @param userId      用户 ID
     * @param destination 目的地
     * @param interests   兴趣列表 JSON
     * @param title       行程标题
     */
    @Override
    public void recordTrip(Long userId, String destination, String interests, String title,
                           BigDecimal budget, String party) {
        // F69/B3-3：画像写入口 2（行程生成）按 userId 串行化
        // X-7b：synchronized→LockPort（Supplier 化尾部补 return null，语义等价）
        lockPort.executeWithLock("profile:" + userId, () -> {
        try {
            int tripsSize = recordTripWithRetry(userId, destination, interests, title, budget, party);

            // AC-1c（L16）：interests→当前时段 preferred_tags 聚合
            // （E-33 travel.profile.slot-enabled 同键 gate；fail-open 不影响画像更新主链路）
            enrichSlotTagsFromInterests(userId, interests);

            // F64/B2：历史行程条目超阈值时异步 LLM 压缩（控体积）。
            if (tripsSize > HISTORY_COMPACT_THRESHOLD) {
                // F75/B3-5：压缩纳入统一后台 LLM 治理，超限降级跳过（不影响画像更新）
                llmGovernor.runBackground("profile-compact", () -> compactHistory(userId));
            }

            // M17-2：行程完成后异步重算行为画像（recordTrip 仅 planning 进程调用，
            // 即行为重算天然只在有 TripFactsPort 的进程发生；失败由服务内部吞掉）
            llmGovernor.runBackground("behavior-recompute",
                    () -> behaviorProfileService.recomputeIfEnabled(userId));
        } catch (Exception e) {
            log.warn("画像自动更新失败（不影响主流程）: userId={}, error={}", userId, e.getMessage());
        }
        return null;
        });
    }

    /**
     * M3-22：recordTrip 读-改-写（每次重试重读最新行并重新应用变更，
     * 目的地/兴趣/行程均去重，totalTrips 每次提交只 +1），返回行程条目数供压缩触发判断。
     */
    private int recordTripWithRetry(Long userId, String destination, String interests,
                                    String title, BigDecimal budget, String party) {
        for (int attempt = 0; ; attempt++) {
            TravelProfile profile = getByUserId(userId);

            // F53：预算区间与出行风格随行程更新（此前从未更新）。
            if (budget != null) {
                profile.setBudgetRange(budget + "元");
            }
            profile.setTravelStyle(mapTravelStyle(party));

            // 添加目的地（去重）
            List<String> destinations = JsonUtils.parseList(profile.getPreferredDestinations(), String.class);
            if (!destinations.contains(destination)) {
                destinations.add(destination);
                if (destinations.size() > MAX_DESTINATIONS) destinations.remove(0);  // 保留最近 10 个
            }
            profile.setPreferredDestinations(JsonUtils.toJson(destinations));

            // 添加兴趣（去重）
            List<String> currentInterests = JsonUtils.parseList(profile.getPreferredInterests(), String.class);
            List<String> newInterests = JsonUtils.parseList(interests, String.class);
            for (String interest : newInterests) {
                if (!currentInterests.contains(interest)) {
                    currentInterests.add(interest);
                }
            }
            // B3-4/F72：兴趣上限（保留最近 MAX_INTERESTS 个，防止无界膨胀）
            if (currentInterests.size() > MAX_INTERESTS) {
                currentInterests = new ArrayList<>(
                        currentInterests.subList(currentInterests.size() - MAX_INTERESTS, currentInterests.size()));
            }
            profile.setPreferredInterests(JsonUtils.toJson(currentInterests));

            // F53：历史行程按标题去重（同名行程只保留一条），最新放前面，最多 20 条。
            // F64/B2：history_trips 被 LLM 压缩后不再是 JSON 数组；追加时保留摘要并置顶新行程。
            List<String> trips = parseHistoryTrips(profile.getHistoryTrips());
            trips.removeIf(t -> title.equals(t));
            trips.add(0, title);  // 最新的放前面
            if (trips.size() > 20) trips = new ArrayList<>(trips.subList(0, 20));
            profile.setHistoryTrips(JsonUtils.toJson(trips));

            // 更新行程计数
            profile.setTotalTrips(profile.getTotalTrips() + 1);
            // M17-1：写入来源观测
            profile.setUpdatedSource("record-trip");

            // F53：显式刷新 updated_at。
            profile.setUpdatedAt(LocalDateTime.now());
            if (profileMapper.updateById(profile) > 0) {
                log.info("画像自动更新: userId={}, destination={}, totalTrips={}",
                        userId, destination, profile.getTotalTrips());
                return trips.size();
            }
            if (attempt >= OPTIMISTIC_RETRY_TIMES) {
                log.warn("画像自动更新乐观锁冲突重试耗尽: userId={}", userId);
                throw new BusinessException(ErrorCode.PROFILE_CONFLICT.code(),
                        ErrorCode.PROFILE_CONFLICT.message());
            }
            log.info("画像自动更新乐观锁冲突，重读重试: userId={}, attempt={}", userId, attempt + 1);
        }
    }

    /**
     * F64/B2：解析 history_trips。压缩摘要（非 JSON 数组）时作为单个尾部条目保留，
     * 保证压缩后仍可继续追加新行程，不会因 JSON 解析失败导致整轮更新被吞掉。
     */
    private static List<String> parseHistoryTrips(String raw) {
        if (raw == null || raw.isBlank() || "[]".equals(raw.trim())) {
            return new ArrayList<>();
        }
        if (raw.trim().startsWith("[")) {
            try {
                return new ArrayList<>(JsonUtils.parseList(raw, String.class));
            } catch (Exception ignored) {
                // 非合法 JSON 数组：按普通摘要文本处理
            }
        }
        List<String> list = new ArrayList<>();
        list.add(raw.trim());
        return list;
    }

    /**
     * F70：null / 空串 / 字面量 "null"（不区分大小写）视为"未提及"。
     */
    private static boolean isPresent(String s) {
        return s != null && !s.isBlank() && !"null".equalsIgnoreCase(s.trim());
    }

    /**
     * F70：合并两个 JSON 字符串列表（去重、保留原顺序、新值追加在后）。
     * 任一侧非合法 JSON 时按单个元素处理，保证不抛异常。
     */
    private static String mergeJsonList(String existingJson, String newJson, int cap) {
        List<String> merged = new ArrayList<>();
        if (isPresent(existingJson)) {
            try {
                merged.addAll(JsonUtils.parseList(existingJson, String.class));
            } catch (Exception ignored) {
                merged.add(existingJson.trim());
            }
        }
        if (isPresent(newJson)) {
            try {
                for (String item : JsonUtils.parseList(newJson, String.class)) {
                    if (!merged.contains(item)) {
                        merged.add(item);
                    }
                }
            } catch (Exception ignored) {
                String t = newJson.trim();
                if (!merged.contains(t)) {
                    merged.add(t);
                }
            }
        }
        if (merged.size() > cap) {
            merged = new ArrayList<>(merged.subList(merged.size() - cap, merged.size()));
        }
        return JsonUtils.toJson(merged);
    }

    /** F70：travel_style 仅接受三种合法枚举值（CY-A3：合法值域委托枚举单源） */
    private static boolean isValidTravelStyle(String s) {
        return com.travel.common.enums.TravelStyle.parseOrNull(s) != null;
    }

    /** M11-4：消费水平仅接受三种合法枚举值（CY-A3：合法值域委托枚举单源） */
    private static boolean isValidConsumeLevel(String s) {
        return com.travel.common.enums.ConsumeLevel.parseOrNull(s) != null;
    }

    /**
     * F64/B2：把 history_trips 压缩为简洁摘要（如"北京3日游×2、上海5日游×1"）。
     * 异步执行，失败不影响主流程。
     */
    private void compactHistory(Long userId) {
        // F69/B3-3：画像写入口 3（异步压缩）按 userId 串行化
        // X-7b：synchronized→LockPort（Supplier 化 bare return→return null，语义等价）
        lockPort.executeWithLock("profile:" + userId, () -> {
        try {
            for (int attempt = 0; ; attempt++) {
            TravelProfile p = getByUserId(userId);
            String trips = p.getHistoryTrips();
            if (trips == null || trips.isBlank()
                    || (trips.startsWith("[") && trips.length() <= HISTORY_COMPACT_MAX_CHARS)) {
                return null;
            }
            String prompt = promptTemplates.profileHistoryCompact()
                    .formatted(HISTORY_COMPACT_MAX_CHARS, sanitize(trips));
            String summary = chatModel.call(prompt);
            if (summary == null || summary.isBlank()) {
                return null;
            }
            p.setHistoryTrips(summary.trim());
            // M17-1：摘要双写独立通道（读路径 Phase A 不变，M17-3 起优先消费本列）
            p.setHistorySummary(summary.trim());
            p.setUpdatedSource("compact");
            p.setUpdatedAt(LocalDateTime.now());
            if (profileMapper.updateById(p) > 0) {
                log.info("画像历史行程已压缩: userId={}, 长度 {} -> {}",
                        userId, trips.length(), summary.trim().length());
                return null;
            }
            if (attempt >= OPTIMISTIC_RETRY_TIMES) {
                log.warn("画像压缩乐观锁冲突重试耗尽: userId={}", userId);
                return null;
            }
            log.info("画像压缩乐观锁冲突，重读重试: userId={}, attempt={}", userId, attempt + 1);
            }
        } catch (Exception e) {
            log.warn("画像历史行程压缩失败（不影响主流程）: userId={}, error={}", userId, e.getMessage());
        }
        return null;
        });
    }

    /**
     * AC-1c（L16）：行程完成后把 interests 标签并入当前时段 slot 的 preferred_tags
     * （interests 为 JSON 数组字符串；slotId=ChatService.slotOf 同源 hour/4 六桶；
     * 整段 try-catch 副作用——任何异常只 WARN，不影响 recordTrip 主链路）。
     */
    private void enrichSlotTagsFromInterests(Long userId, String interests) {
        if (!slotEnrichEnabled || slotEnrichPort == null) {
            return;
        }
        try {
            List<String> tags = JsonUtils.parseList(interests, String.class);
            if (tags == null || tags.isEmpty()) {
                return;
            }
            slotEnrichPort.enrichSlotTags(userId, ChatService.slotOf(LocalDateTime.now()), tags);
        } catch (Exception e) {
            log.warn("[ProfileSlot] 行程标签聚合失败（不影响画像更新）: userId={}, err={}",
                    userId, e.getMessage());
        }
    }

    /**
     * AC-2b：推断风格回写（InferredStylePort 实现，BehaviorProfileService 重算后调用）。
     *
     * <p>方案条件：推断非 null（调用方保证+本方法再防御）+ updated_source≠"update"
     * （保留用户显式设置值）。乐观锁同 update 路径（@Version 重读重试，X-7b 锁内）；
     * updated_source="inferred"；值域防御=F70/M11-4 校验器过滤（AC-2a 输出已合法，
     * 双保险）；整段 try-catch fail-open（P0⑥ 同构：不外抛）。</p>
     */
    @Override
    public void applyInferredStyle(Long userId, String travelStyle, String consumeLevel) {
        if (userId == null) {
            return;
        }
        // 值域防御：非法值置 null（不更新该列），双 null 直接返回
        if (travelStyle != null && !isValidTravelStyle(travelStyle)) {
            log.warn("[Profile] 推断 travelStyle 非法值域，忽略: userId={}, value={}", userId, travelStyle);
            travelStyle = null;
        }
        if (consumeLevel != null && !isValidConsumeLevel(consumeLevel)) {
            log.warn("[Profile] 推断 consumeLevel 非法值域，忽略: userId={}, value={}", userId, consumeLevel);
            consumeLevel = null;
        }
        if (travelStyle == null && consumeLevel == null) {
            return;
        }
        final String style = travelStyle;
        final String consume = consumeLevel;
        lockPort.executeWithLock("profile:" + userId, () -> {
            try {
                for (int attempt = 0; ; attempt++) {
                    TravelProfile p = getByUserId(userId);
                    // 方案条件：updated_source="update"（用户显式设置）优先保留，跳过回写
                    if ("update".equals(p.getUpdatedSource())) {
                        log.debug("[Profile] 用户显式设置风格，跳过推断回写: userId={}", userId);
                        return null;
                    }
                    if (style != null) {
                        p.setTravelStyle(style);
                    }
                    if (consume != null) {
                        p.setConsumeLevel(consume);
                    }
                    p.setUpdatedSource("inferred");
                    p.setUpdatedAt(LocalDateTime.now());
                    if (profileMapper.updateById(p) > 0) {
                        log.info("[Profile] 推断风格回写: userId={}, style={}, consume={}",
                                userId, p.getTravelStyle(), p.getConsumeLevel());
                        return null;
                    }
                    if (attempt >= OPTIMISTIC_RETRY_TIMES) {
                        log.warn("[Profile] 推断回写乐观锁冲突重试耗尽: userId={}", userId);
                        return null;
                    }
                    log.info("[Profile] 推断回写乐观锁冲突，重读重试: userId={}, attempt={}",
                            userId, attempt + 1);
                }
            } catch (Exception e) {
                log.warn("[Profile] 推断风格回写失败（不影响主流程）: userId={}, error={}",
                        userId, e.getMessage());
            }
            return null;
        });
    }

    /**
     * 出行人员 → 出行风格映射（F53；未识别默认 COMFORT）
     */
    /** CK-D2a：party→style 映射 yml 单源（wordLists.partyStyleMap；空/缺键/未识别=
     *  default COMFORT=现状语义，非 fail-fast）。 */
    private String mapTravelStyle(String party) {
        if (party == null) {
            return "COMFORT";
        }
        java.util.Map<String, String> map = wordLists == null ? null : wordLists.getPartyStyleMap();
        if (map == null || map.isEmpty()) {
            return "COMFORT";
        }
        return map.getOrDefault(party, "COMFORT");
    }

}
