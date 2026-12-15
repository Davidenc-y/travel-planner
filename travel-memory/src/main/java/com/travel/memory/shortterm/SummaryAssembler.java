package com.travel.memory.shortterm;

import org.springframework.beans.factory.ObjectProvider;
import com.travel.common.entity.chat.ChatMessage;
import com.travel.common.util.JsonUtils;
import com.travel.memory.shortterm.SessionMemoryPort;
import com.travel.memory.shortterm.ShortTermMemoryProperties;
import com.travel.memory.shortterm.SummaryStorePort;
import com.travel.memory.shortterm.WindowComposer;
import com.agentic.framework.memory.core.RollingSummarizer;
import com.agentic.framework.memory.config.LlmGovernor;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * 摘要域协作件（MM-3.1，自 SessionMemoryServiceImpl 原样迁出）。
 *
 * <p>承载摘要读写（Redis 双 key）、滚动压缩（F58/B1.2）、收口全量重算（M4-4）、
 * 语义保真校验与输出硬约束（F58/B1.2）。方法体与迁出前逐字一致；会话消息经
 * {@link Supplier} 惰性取数——由调用方（SessionMemoryServiceImpl）提供其请求内
 * 消息快照入口，保持"异步线程各自独立加载"的原语义（后台线程上 ThreadLocal
 * 缓存为空 → 重新走 SessionStorePort 加载）。</p>
 *
 * <p>M24（E3）闸门 3：摘要输入剔除 DETOUR 轮的判定与静态过滤一并迁入本类。</p>
 */
@Slf4j
@Component
public class SummaryAssembler {

    private final ChatModel chatModel;
    private final SummaryStorePort summaryStore;
    private final ShortTermMemoryProperties props;
    // F75/B3-5：LLM 调用统一治理（后台摘要纳入并发许可）
    private final LlmGovernor llmGovernor;
    // M3-20：Prompt 模板外置（P1-17）
    private final PromptTemplates promptTemplates;
    // MM-3.2：token 工具单一同源点（替代 3.1 临时同源副本）
    private final WindowComposer windowComposer;

    /** CX-B6：摘要保真校验失败日计数（可选依赖=零 ctor 涟漪；本类既有 required=false 字段先例同款）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.memory.knowledge.RagQualityCounters ragQualityCounters;

    // M24（E3）：DETOUR 摘要过滤（闸门 3）——可选依赖（测试直构时为 null=不过滤）
    // U-3b 审计实施（B 案）：原行内 FQN 双字段改经中立端口注入（DetourSessionFilterAdapter 委托）
    /** CK-E2：Provider 型收敛（原 @Autowired(required=false) 字段注入；bean 缺省/直构
     *  未注值=getIfAvailable() 返回 null=不过滤）。@Qualifier 显式构造器签名不变（R4.1 同律）。 */
    @Autowired(required = false)
    private ObjectProvider<com.travel.memory.detour.SessionDetourFilterPort> detourFilterPortProvider;

    /**
     * CB-2a：统一消毒 Port（框架 ContentSanitizerPort 纯 POJO——业务装配侧
     * MemorySanitizerWiring @Bean 注册：注入 block/warn+ROLE_TOKENS+毒性 block
     * 同源单编译）。可选注入（null=恒等=既有直构测试零破坏）；removal-only
     * never-ADD。双面应用：renderTemplate 的 input（压缩 LLM 看不到注入原文=掐
     * 胁迫源头）+ callLlm 的输出（防模型回声词汇持久化）+校验面（CB-1c）。
     */
    @Autowired(required = false)
    ObjectProvider<com.agentic.framework.core.content.ContentSanitizerPort> contentSanitizerPortProvider; // 包级=同包测试直设面（原字段同形态）

    /** CB-2a：消毒入口（包私有=单测执法；Port 缺省=恒等）。 */
    String scrub(String text) {
        var sanitizer = contentSanitizerPortProvider == null
                ? null : contentSanitizerPortProvider.getIfAvailable();
        if (text == null || sanitizer == null) {
            return text;
        }
        return sanitizer.sanitize(text);
    }

    public SummaryAssembler(@Qualifier("lightModel") ChatModel chatModel,
                            SummaryStorePort summaryStore,
                            ShortTermMemoryProperties props,
                            LlmGovernor llmGovernor,
                            PromptTemplates promptTemplates,
                            WindowComposer windowComposer) {
        this.chatModel = chatModel;
        this.summaryStore = summaryStore;
        this.props = props;
        this.llmGovernor = llmGovernor;
        this.promptTemplates = promptTemplates;
        this.windowComposer = windowComposer;
    }

    /**
     * M4-1a/P0-1：摘要双 key CAS 原子写入脚本（版本冲突放弃，滚动/收口共用）。
     * 语义见 resources/lua/save_summary_cas.lua。
     
 M24（E3）闸门 3：摘要输入剔除 DETOUR 轮（确定性重评：用户消息命中→该轮 user+紧随 assistant 一并剔除）。 */
    public static java.util.List<ChatMessage> filterDetourTurns(java.util.List<ChatMessage> messages,
                                                         java.util.function.Predicate<String> detourPredicate) {
        if (messages == null || messages.isEmpty()) {
            return messages;
        }
        java.util.List<ChatMessage> out = new java.util.ArrayList<>();
        boolean skipAssistant = false;
        for (ChatMessage m : messages) {
            boolean isUser = m.getRole() != null && "user".equalsIgnoreCase(m.getRole());
            if (isUser) {
                boolean detour = detourPredicate.test(m.getContent());
                skipAssistant = detour;
                if (detour) {
                    continue;
                }
            } else if (skipAssistant) {
                continue; // 剔除 detour 用户消息紧随的 assistant 回复
            }
            out.add(m);
        }
        return out;
    }

    /** M24（E3）：闸门 3 生效判定（配置/匹配器缺失 = 不过滤）。 */
    private boolean summaryFilterActive() {
        return detourFilterPortProvider != null && detourFilterPortProvider.getIfAvailable() != null; // U-3b：开关+匹配已封装于 Port 实现（关闭时 Port.shouldFilter 恒 false）
    }

    public SessionMemoryPort.SummaryInfo getSummaryInfo(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return new SessionMemoryPort.SummaryInfo("", null, 0);
        }
        String text = summaryStore.loadSummaryText(sessionId);
        String metaJson = summaryStore.loadSummaryMeta(sessionId);
        Long lastMessageId = null;
        int version = 0;
        if (metaJson != null) {
            try {
                Map<?, ?> meta = JsonUtils.fromJson(metaJson, Map.class);
                if (meta != null) {
                    Object id = meta.get("lastMessageId");
                    if (id instanceof Number n) {
                        lastMessageId = n.longValue();
                    }
                    Object v = meta.get("version");
                    if (v instanceof Number nv) {
                        version = nv.intValue();
                    }
                }
            } catch (Exception e) {
                log.warn("[SessionMemory] 摘要 meta 解析失败: sessionId={}, error={}", sessionId, e.getMessage());
            }
        }
        return new SessionMemoryPort.SummaryInfo(text == null ? "" : text, lastMessageId, version);
    }

    public void summarizeAsync(String sessionId, Supplier<List<ChatMessage>> messagesSupplier) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        // F75/B3-5：摘要生成纳入统一后台 LLM 治理，并发上限内执行，超限降级跳过
        llmGovernor.runBackground("session-summary", () -> doSummarize(sessionId, messagesSupplier));
    }

    /**
     * M4-4/P1-1：会话收口摘要（全量重算，绕过滚动门控；同步执行）。
     *
     * <p>与 doSummarize 的差异：输入为全量消息原文（不拼旧摘要）；无 refresh-turns
     * 门控；meta.summaryType=final；CAS 失败/生成失败返回 false 且不改动既有摘要
     * （保留旧摘要，由收口器重试）。许可治理与超时预算由 SessionFinalizer 负责。</p>
     */
    public boolean finalizeSummary(String sessionId, Supplier<List<ChatMessage>> messagesSupplier) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        try {
            List<ChatMessage> messages = messagesSupplier.get();
            if (messages == null || messages.isEmpty()) {
                return true; // 空会话：无需收口，视为成功（由调用方落空摘要标记）
            }
            SessionMemoryPort.SummaryInfo info = getSummaryInfo(sessionId);
            // M24（E3）闸门 3：收口摘要同样剔除 DETOUR 轮
            if (summaryFilterActive()) {
                messages = filterDetourTurns(messages,
                        content -> { var f = detourFilterPortProvider == null ? null : detourFilterPortProvider.getIfAvailable();
                                return f != null && f.shouldFilter(content); });
                // CX 实弹修正（2026-12-07）：整段会话都是 DETOUR 轮 → 过滤后为空。原先仍对空输入调模型生成摘要，
                // 随后对空列表取 lastMessageId 抛 IndexOutOfBounds（启动补偿每次重试都再失败）。改与空会话同款：
                // 无需收口，返回 true（调用方落空串标记，不再重扫）。
                if (messages.isEmpty()) {
                    return true;
                }
            }
            String fullText = buildFullText(messages, props.getSummaryMaxChars());
            // CA-3b：收口摘要生成+保真校验循环同样收敛框架骨架（语义逐字节等价；
            // 骨架返回约定：空串=生成空白；null=校验未通过保留旧摘要）
            String summary = RollingSummarizer.summarizeValidated(ports, fullText,
                    props.getSummaryHardMaxTokens(), props.getSummaryRetryTimes(),
                    "\n\n【必须补充】", missing -> String.join("、", missing),
                    props.isSummaryValidate() ? this::validateSummary : null,
                    unresolvedRepair());
            if (summary == null) {
                log.warn("[SessionMemory] 收口摘要保真校验未通过，保留旧摘要: sessionId={}", sessionId);
                return false;
            }
            if (summary.isEmpty()) {
                log.warn("[SessionMemory] 收口摘要生成为空: sessionId={}", sessionId);
                return false;
            }
            summary = enforceHardLimit(summary);
            Long newestId = messages.get(messages.size() - 1).getId();
            boolean saved = saveSummaryChecked(sessionId, info.version(), summary, newestId,
                    info.version() + 1, "final");
            if (saved) {
                log.info("[SessionMemory] 收口摘要已保存: sessionId={}, version={}, lastMessageId={}",
                        sessionId, info.version() + 1, newestId);
            }
            return saved;
        } catch (Exception e) {
            log.warn("[SessionMemory] 收口摘要失败（保留旧摘要）: sessionId={}, error={}",
                    sessionId, e.getMessage());
            return false;
        }
    }

    // ==================== 内部 ====================

    private void doSummarize(String sessionId, Supplier<List<ChatMessage>> messagesSupplier) {
        try {
            List<ChatMessage> messages = messagesSupplier.get();
            if (messages == null || messages.isEmpty()) {
                return;
            }
            SessionMemoryPort.SummaryInfo info = getSummaryInfo(sessionId);
            List<ChatMessage> newMessages = new ArrayList<>();
            for (ChatMessage m : messages) {
                if (info.lastMessageId() == null || m.getId() > info.lastMessageId()) {
                    newMessages.add(m);
                }
            }
            // F58/B1.2：滚动刷新门控——已有摘要且新增 user 轮数 < refreshTurns 时仅续期。
            if (info.lastMessageId() != null) {
                int newUserTurns = 0;
                for (ChatMessage m : newMessages) {
                    if (m.getRole() != null && "user".equalsIgnoreCase(m.getRole())) {
                        newUserTurns++;
                    }
                }
                if (newUserTurns < props.getSummaryRefreshTurns()) {
                    refreshTtl(sessionId);
                    return;
                }
            }
            // M24（E3）闸门 3：摘要输入剔除 DETOUR 轮（确定性重评；默认关=零变化）
            if (summaryFilterActive()) {
                newMessages = filterDetourTurns(newMessages,
                        content -> { var f = detourFilterPortProvider == null ? null : detourFilterPortProvider.getIfAvailable();
                                return f != null && f.shouldFilter(content); });
            }
            String incremental = buildFullText(newMessages, props.getSummaryMaxChars());
            if (incremental.isBlank()) {
                if (!info.isEmpty()) {
                    refreshTtl(sessionId); // 无新增则仅续期
                }
                return;
            }

            // CA-3b：增量与旧摘要合并收敛框架骨架（分区标签留业务，形态逐字节等价）
            String input = RollingSummarizer.merge(info.text(), incremental,
                    "【旧摘要】\n", "\n\n【新增对话】\n");

            // CA-3b：生成+保真校验重压缩循环收敛框架 RollingSummarizer 骨架
            // （R5-3 端口注入：模板/lightModel/校验函数/补充标签留业务，循环形态中立）。
            // M7-8 语义保持：校验必须针对"实际生成输入"（旧摘要+新增对话）——input 即合并面。
            // 骨架返回约定：空串=生成空白（宿主跳过保存）；null=校验未通过（宿主降级不保存）。
            String summary = RollingSummarizer.summarizeValidated(ports, input,
                    props.getSummaryHardMaxTokens(), props.getSummaryRetryTimes(),
                    "\n\n【必须补充】", missing -> String.join("、", missing),
                    props.isSummaryValidate() ? this::validateSummary : null,
                    unresolvedRepair());
            if (summary == null) {
                log.warn("[SessionMemory] 摘要保真校验未通过，降级不保存: sessionId={}", sessionId);
                com.agentic.framework.core.observe.DegradationRecorder.shared().record("summary_validate_fail");   // CX-B6：降级计数
                if (ragQualityCounters != null) {
                    ragQualityCounters.recordSummaryValidateFail();   // CX-B6：日计数（与 judgefallback 同构；RagQualityCounters 缺席=直构面跳过）
                }
                return; // 调用方本轮回退原文窗口
            }
            if (summary.isEmpty()) {
                log.warn("[SessionMemory] 摘要生成为空，跳过保存: sessionId={}", sessionId);
                return;
            }

            // 输出硬约束：超限二次压缩 → 仍超则截断
            summary = enforceHardLimit(summary);

            Long newestId = messages.get(messages.size() - 1).getId();
            boolean saved = saveSummaryChecked(sessionId, info.version(), summary, newestId,
                    info.version() + 1, null);
            if (saved) {
                log.info("[SessionMemory] 会话摘要已保存: sessionId={}, version={}, lastMessageId={}, 长度={}",
                        sessionId, info.version() + 1, newestId, summary.length());
            }
        } catch (Exception e) {
            log.warn("[SessionMemory] 摘要生成失败（降级为原文窗口）: sessionId={}, error={}",
                    sessionId, e.getMessage());
            com.agentic.framework.core.observe.DegradationRecorder.shared().record("summary_error");   // CX-B6：降级计数
        }
    }

    private String callSummarize(String input, int maxTokens) {
        String prompt = promptTemplates.sessionSummary().formatted(maxTokens, input);
        String result = chatModel.call(prompt);
        return result == null ? "" : result.trim();
    }

    /**
     * 语义保真校验：对比原对话与摘要，返回缺失的关键点列表（空=通过）
     */
    @SuppressWarnings("unchecked")
    private List<String> validateSummary(String original, String summary) {
        // CY-D4 op b4（W-9）：原文不含任何旅行词=非旅行会话，直接通过（零模型调用）
        List<String> travelWords = props.getSummaryValidateTravelWords();
        if (travelWords == null || travelWords.isEmpty()
                || travelWords.stream().noneMatch(original::contains)) {
            return List.of();
        }
        try {
            // CB-1c/E-134：校验面消毒——original 经 scrub 进判定 prompt（与压缩输入同水位；
            // summary 面已在 callLlm 出口 scrub 过）
            String prompt = promptTemplates.sessionSummaryValidate().formatted(scrub(original), summary);
            String response = chatModel.call(prompt);
            String json = extractJson(response);
            if (json == null) {
                // CY-D6 op3：解析失败视为通过面也计数（孤儿指标接读）
                if (ragQualityCounters != null) {
                    ragQualityCounters.recordSummaryValidateFail();
                }
                return List.of(); // 解析失败视为通过，避免误降级
            }
            Map<String, Object> map = JsonUtils.fromJson(json, Map.class);
            if (map == null || Boolean.TRUE.equals(map.get("ok"))) {
                return List.of();
            }
            Object missing = map.get("missing");
            if (missing instanceof List<?> list && !list.isEmpty()) {
                List<String> result = list.stream().map(String::valueOf).toList();
                log.info("[SessionMemory] 摘要保真校验缺失 {} 项", result.size());
                return result;
            }
            return List.of();
        } catch (Exception e) {
            log.debug("[SessionMemory] 保真校验解析失败，视为通过: {}", e.getMessage());
            // CY-D6 op3：异常视为通过面也计数（孤儿指标接读）
            if (ragQualityCounters != null) {
                ragQualityCounters.recordSummaryValidateFail();
            }
            return List.of();
        }
    }

    /** CW-F4（#143）：append-missing 模式在重试仍缺失时追加【补充】并按硬上限截断；strict 模式返回 null=旧行为。 */
    private java.util.function.BiFunction<String, List<String>, String> unresolvedRepair() {
        if (!"append-missing".equalsIgnoreCase(props.getSummaryValidateMode())) {
            return null;
        }
        int maxChars = Math.max(100, props.getSummaryHardMaxTokens() * 2);
        return (summary, missing) -> {
            String repaired = summary + "\n\n【补充】" + String.join("、", missing);
            return repaired.length() > maxChars ? repaired.substring(0, maxChars) : repaired;
        };
    }

    private String extractJson(String response) {
        return com.travel.common.util.AgentOutputUtils.extractJson(response);
    }

    /**
     * 输出硬约束：token 超限 → 二次压缩 → 仍超 → 语义截断
     */
    private String enforceHardLimit(String summary) {
        int hard = props.getSummaryHardMaxTokens();
        if (windowComposer.estimateTokens(summary) <= hard) {
            return summary;
        }
        String recompressed = callSummarize(
                com.travel.common.util.PromptFiles.get("session_summary_recompress")
                        .formatted(hard, summary), hard);
        if (recompressed.isBlank() || windowComposer.estimateTokens(recompressed) > hard) {
            String truncated = windowComposer.truncateByTokens(
                    recompressed.isBlank() ? summary : recompressed, hard);
            log.warn("[SessionMemory] 摘要超限，已二次压缩/截断: tokens={}",
                    windowComposer.estimateTokens(truncated));
            return truncated;
        }
        return recompressed;
    }

    /**
     * M4-1a/P0-1：带 CAS 保护的摘要写入入口（滚动/收口共用）。
     *
     * <p>casEnabled=true 走 Lua CAS（expectedVersion 不匹配即放弃，版本较大者胜）；
     * false 走旧的双 set 路径（回滚开关）。summaryType 供收口摘要标记 final（M4-4）。</p>
     */
    private boolean saveSummaryChecked(String sessionId, int expectedVersion, String text,
                                        Long lastMessageId, int newVersion, String summaryType) {
        if (!props.isCasEnabled()) {
            saveSummary(sessionId, text, lastMessageId, newVersion);
            return true;
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("lastMessageId", lastMessageId);
        meta.put("version", newVersion);
        if (summaryType != null) {
            meta.put("summaryType", summaryType);
        }
        long ttlSeconds = TimeUnit.DAYS.toSeconds(props.getSummaryTtlDays());
        // CA-3b：CAS 写入经框架 saveViaCas 单次尝试端口（writeCas 带返回值；冲突放弃
        // =宿主语义逐字节等价，由下一轮滚动自然重算）
        boolean written = RollingSummarizer.saveViaCas(ports, sessionId, expectedVersion, text,
                JsonUtils.toJson(meta), ttlSeconds);
        if (!written) {
            log.warn("[SessionMemory] 摘要版本冲突放弃写入: sessionId={}, expectedVersion={}",
                    sessionId, expectedVersion);
            return false;
        }
        return true;
    }

    private void saveSummary(String sessionId, String text, Long lastMessageId, int version) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("lastMessageId", lastMessageId);
        meta.put("version", version);
        summaryStore.saveSummaryPair(sessionId, text, JsonUtils.toJson(meta),
                props.getSummaryTtlDays());
    }

    private void refreshTtl(String sessionId) {
        String text = getSummaryInfo(sessionId).text();
        if (!text.isBlank()) {
            summaryStore.refreshTtl(sessionId, props.getSummaryTtlDays());
        }
    }

    /**
     * CA-3b：收敛框架 {@link RollingSummarizer#buildWindowText}——宿主旧实现超限单条
     * break 整条丢弃（该窗口"摘要缺失仅续期"）修为 clip 至窗口预算+截断标记（缺陷修复
     * 披露：该窗口变"截断体摘要生成"）；正常未超限窗口逐字节等价（超限判定仅按
     * content 长度计的宿主 quirk 同构保真）。截断标记文案留业务。
     */
    private String buildFullText(List<ChatMessage> messages, int maxChars) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }
        List<RollingSummarizer.Entry> entries = new ArrayList<>(messages.size());
        for (ChatMessage m : messages) {
            entries.add(new RollingSummarizer.Entry(m.getRole(), m.getContent()));
        }
        return RollingSummarizer.buildWindowText(entries, maxChars, "…（已截断）");
    }

    /** CA-3b/CB-3d：SummarizerPorts 业务装配（R5-3——模板/lightModel/存储键留业务 lambda）；
     * CB-3d：上提 final 字段（原 ports() 每调用新匿名实例）+readOld 死端口随接口删除。 */
    private final RollingSummarizer.SummarizerPorts ports = new RollingSummarizer.SummarizerPorts() {

        @Override
        public boolean writeCas(String sessionId, int expectedVersion, String text,
                                String metaJson, long ttlSeconds) {
            return summaryStore.saveSummaryCas(sessionId, expectedVersion, text, metaJson, ttlSeconds);
        }

        @Override
        public String callLlm(String prompt, int maxTokens) {
            // CA-audit8 出面：压缩输出消毒（防回声词汇持久化入 Redis 摘要）
            return scrub(chatModel.call(prompt));
        }

        @Override
        public String renderTemplate(int maxTokens, String input) {
            // CA-audit8 入面：压缩输入消毒（与 compose-exit 同源同水位——持久产物水位
            // 不低于实时产物；LLM 看不到注入原文=掐胁迫源头）
            return promptTemplates.sessionSummary().formatted(maxTokens, scrub(input));
        }
    };
}
