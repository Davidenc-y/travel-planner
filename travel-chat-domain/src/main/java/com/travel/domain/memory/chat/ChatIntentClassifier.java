package com.travel.domain.memory.chat;

import com.travel.common.trace.SpanCollector;
import org.springframework.beans.factory.annotation.Autowired;
import com.travel.common.config.ChatIntent;

import com.travel.common.util.JsonUtils;
import com.travel.common.config.ChatWordLists;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.travel.common.util.AgentOutputUtils.containsAny;

/**
 * 对话入口意图分类器（F85 第二步）。
 *
 * <p>确定性规则优先 + LLM 兜底 + LRU 缓存，完全镜像 knowledge 侧
 * QueryUnderstandingService 已验证模式；分类失败/不确定回退 PLANNING（最重但最安全）。</p>
 */
@Slf4j
@Service
public class ChatIntentClassifier {

    private final ChatModel chatModel;
    private final ChatIntentProperties properties;
    // M3-20：Prompt 模板外置（P1-17）
    private final PromptTemplates promptTemplates;
    // M18-1：意图词表单源（travel.chat.word-lists.intents，Map 注入）
    private final ChatWordLists wordLists;
    /** 意图 LRU 缓存（access-order，容量由配置 cacheSize 控制） */
    /** CN-F10：LruTtlCache 组合（纯容量 LRU 语义等价）。 */
    private final com.agentic.framework.core.util.LruTtlCache<String, ChatIntent> cache;

    /** CL-E1：约束管线总闸（travel.precise-constraint.enabled，committed false=观测期；
     *  true=触发词命中硬路由 PRECISE_CONSTRAINT；默认 false=零路由零行为）。 */
    @org.springframework.beans.factory.annotation.Value(
            "${travel.precise-constraint.enabled:false}")
    private boolean preciseConstraintEnabled;

    /** CN-K1a：用户段围栏开关（travel.guard.user-fence.enabled；CT-D1 safe-by-default：
     *  码内默认 true（CK-D7 翻真后的安全向收敛）——yml 显式键保留=覆写位；包级 setter=单测直设面）。 */
    @org.springframework.beans.factory.annotation.Value("${travel.guard.user-fence.enabled:true}")
    private boolean userFenceEnabled;

    /** 开关覆盖面（包级=单测直设）。 */
    void setUserFenceEnabled(boolean enabled) {
        this.userFenceEnabled = enabled;
    }

    // M7-6：意图分类为高频短输出 → light 角色（注册表默认 qwen-flash），避免旗舰模型成本浪费
    /** S-B6a：Span 采集挂点（Z-4e：构造注入统一——SpanCollector 为 @Component bean，注入语义与 optional setter 等价） */
    private final SpanCollector spanCollector;

    public ChatIntentClassifier(@Qualifier("lightModel") ChatModel chatModel,
                                ChatIntentProperties properties,
                                PromptTemplates promptTemplates,
                                ChatWordLists wordLists,
                                SpanCollector spanCollector) {
        this.chatModel = chatModel;
        this.properties = properties;
        this.promptTemplates = promptTemplates;
        this.wordLists = wordLists;
        this.spanCollector = spanCollector;
        this.cache = new com.agentic.framework.core.util.LruTtlCache<>(
            Math.max(1, properties.getCacheSize()), Long.MAX_VALUE / 4); // CN-F10：近永不过期（MAX 溢出面规避）
    }

    /**
     * 意图分类入口：规则优先 →（可选）LLM 兜底 → 回退 PLANNING；结果 LRU 缓存
     */
    public ChatIntent classify(String message) {
        // S-B6a：意图分类段 span（requestId 取自既有 TraceContext 同线程上下文）
        String rid = com.agentic.framework.trace.core.TraceContext.active()
                ? com.agentic.framework.trace.core.TraceContext.current().requestId : null;
        SpanCollector.Span span = rid == null ? null : spanCollector.startSpan(rid, "intent", "pipeline");
        try {
            ChatIntent intent = doClassify(message);
            if (span != null) {
                spanCollector.endSpan(rid, span, "ok", Map.of("intent", String.valueOf(intent)));
            }
            return intent;
        } catch (RuntimeException e) {
            if (span != null) {
                spanCollector.endSpan(rid, span, "error", Map.of("intent", "UNKNOWN"));
            }
            throw e;
        }
    }

    /** S-B6a：原 classify 本体提取 */
    private ChatIntent doClassify(String message) {
        String q = message == null ? "" : message.trim();
        if (q.isBlank()) {
            return ChatIntent.PLANNING;
        }
        if (!properties.isEnabled()) {
            return ChatIntent.PLANNING;
        }
        // M6-56/T6：缓存键哈希化——避免明文原文常驻内存（隐私面收窄）；
        // SHA-256 碰撞可忽略，哈希化不影响规则/LLM 判定本身
        String cacheKey = cacheKey(q);
        ChatIntent cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        ChatIntent result = ruleBased(q);
        boolean fromRule = (result != null); // CK-A1（G-12）：规则命中才可落缓存
        boolean llmJudged = false;
        if (result == null && properties.isLlmFallback() && chatModel != null) {
            ChatIntent llm = extractByLlm(q);
            llmJudged = (llm != null);
            result = llm != null ? llm : ChatIntent.PLANNING;
            log.info("[ChatIntent] LLM 判定: query={}, intent={}", com.travel.common.util.LogHash.of(q.replaceAll("\\p{Cntrl}", "")), result); // CX-B6（S-15）：原文收敛 len/hash（原剥控制字符语义并入）
        }
        if (result == null) {
            result = ChatIntent.PLANNING;
        }
        // CK-A1（G-12）：缓存条件化——LLM 失败兜底 PLANNING 与 enabled=false 兜底不落缓存
        // （兜底产物非判定结果，落缓存=同一 query 后续永走 PLANNING，G-12 整批中毒根除）
        if (properties.getCacheSize() > 0 && (fromRule || llmJudged)) {
            cache.put(cacheKey, result);
        }
        return result;
    }

    private static String cacheKey(String q) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(q.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return q; // 防御回退（不影响正确性，仅隐私面不变）
        }
    }

    /** CV-G5 C3：规则优先级 yml 单源载体（travel.chat.intent-priority；码内序 retired） */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.travel.domain.config.ChatIntentPriorityProperties intentPriorityProps;

    /** CV-G5：包级供值缝（CL-C10 判例；直构测试供优先级面）。 */
    public void setRulePriorityOverride(java.util.List<ChatIntent> priority) {
        this.rulePriorityOverride = priority;
    }

    private transient volatile java.util.List<ChatIntent> rulePriorityOverride;

    /** 优先级解析：供值缝→yml 绑定（未知名 fail-fast）；两路皆空=空表（ruleBased 走回退面）。 */
    private java.util.List<ChatIntent> rulePriority() {
        java.util.List<ChatIntent> p = rulePriorityOverride;
        if (p == null && intentPriorityProps != null) {
            p = new java.util.ArrayList<>();
            for (String name : intentPriorityProps.getIntentPriority()) {
                try {
                    p.add(ChatIntent.valueOf(name));
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException(
                            "travel.chat.intent-priority 含未知意图名: " + name + "（CV-G5 C3）", e);
                }
            }
        }
        return p == null ? java.util.List.of() : p;
    }

    /**
     * 规则表（M18-1 起词表单源 travel.chat.word-lists.intents）；
     * 优先级从高到低 FUNCTIONAL → PROFILE → CHAT → REFINE → RECALL——
     * 变更词（REFINE）优先于回顾词（RECALL），防止"上次行程帮我优化"误判为回顾。
     *
     * <p>CG-B3③：你好条件化——"你好"仅 ≤6 字短句直答（CHAT）；长句含"你好"
     * （如"你好帮我规划北京"）不再被 CHAT 短路，继续后续优先级/启发词/回退。
     * 其余 CHAT 词（您好/谢谢/再见/在吗/嗨）语义零变。</p>
     */
    /** CK-D2a/CV-G5 B3：问候词 yml 单源（码内兜底 retired；空=调用侧守卫跳过）。 */
    private static String greetingWord(ChatWordLists lists) {
        String w = lists == null ? null : lists.getChatGreetingWord();
        return w == null ? "" : w.trim();
    }

    ChatIntent ruleBased(String q) {
        for (ChatIntent intent : rulePriority()) {
            java.util.List<String> words = wordLists.getIntents().get(intent);
            if (words == null || words.isEmpty()) {
                continue;
            }
            String greeting = greetingWord(wordLists);
            if (intent == ChatIntent.CHAT && q.length() > 6 && !greeting.isEmpty()
                    && containsAny(q, new String[]{greeting})
                    && !containsAny(q, words.stream()
                            .filter(w -> !greeting.equals(w)).toArray(String[]::new))) {
                // 长句且仅"你好"命中 → 不落 CHAT，继续后续优先级
                continue;
            }
            if (containsAny(q, words.toArray(new String[0]))) {
                return intent;
            }
        }
        // CM-B1a：意图硬路由有序规则表（数据驱动泛化；首元素 name-query=CK-A1 语义逐字节
        // 迁移）。按序遍历：命中 words 且未命中 guard-words → 返回该 intent（位置不变=
        // intents 词表后、约束触发与 AL-1 规划启发前；RecallRouteHandler=行程回顾语义，
        // 目标组必须是 FUNCTIONAL 的既有约束由 yml intent 值承载）。
        java.util.List<ChatWordLists.HardRoute> hardRoutes = wordLists.getHardRoutes();
        if (hardRoutes != null) {
            for (ChatWordLists.HardRoute route : hardRoutes) {
                if (route == null || route.getWords() == null || route.getWords().isEmpty()
                        || route.getIntent() == null) {
                    continue;
                }
                if (!containsAny(q, route.getWords().toArray(new String[0]))) {
                    continue;
                }
                if (route.getGuardWords() != null && !route.getGuardWords().isEmpty()
                        && containsAny(q, route.getGuardWords().toArray(new String[0]))) {
                    continue;
                }
                return route.getIntent();
            }
        }
        // CL-E1：约束触发词位（nameQuery 硬路由之后、planning 启发之前=约束语义优先于通用
        // 规划——含"帮我规划+预算"复合查询若落 planning 启发则触发词位死位不可达）。
        // 总闸开=硬路由 PRECISE_CONSTRAINT（E2 管线下批接线）；总闸关=仅 trace 观测列零路由。
        java.util.List<String> triggerWords = wordLists.getConstraintTriggerWords();
        if (triggerWords != null && !triggerWords.isEmpty()
                && containsAny(q, triggerWords.toArray(new String[0]))) {
            if (preciseConstraintEnabled) {
                return ChatIntent.PRECISE_CONSTRAINT;
            }
            if (com.agentic.framework.trace.core.TraceContext.active()) {
                com.agentic.framework.trace.core.TraceContext.current().addPath("constraint-observe");
            }
        }
        // AL-1（GL-1）：规划启发词正判——五类词表均未命中时，强规划词直接 PLANNING，
        // 免落 LLM 兜底（qwen-turbo 把行程问句判 CHAT 的误判面）。词表单源复用
        // wordLists.getHeuristics().getPlanning()（与 PlanningHeuristics 同源），
        // 不新增任何词。位置在五类之后=纯收敛 LLM 兜底子集，既有五类命中零变化。
        if (containsAny(q, wordLists.getHeuristics().getPlanning().toArray(new String[0]))) {
            return ChatIntent.PLANNING;
        }
        return null;
    }

    /**
     * LLM 结构化抽取；返回 null 表示失败/非法（走回退）
     */
    private ChatIntent extractByLlm(String query) {
        try {
            // CN-K1a：用户段围栏统一（QU 面先例同款——com.agentic.framework.core.content.UserFence.wrap 单源；fenceOn=false=字节等值）
            String prompt = promptTemplates.intentClassify()
                    .formatted(com.agentic.framework.core.content.UserFence.wrap(userFenceEnabled, query));
            String response = chatModel.call(prompt);
            String json = extractJson(response);
            if (json == null) {
                return null;
            }
            IntentRaw raw = JsonUtils.fromJson(json, IntentRaw.class);
            if (raw == null || raw.intent() == null) {
                return null;
            }
            try {
                return ChatIntent.valueOf(raw.intent().trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        } catch (Exception e) {
            log.warn("[ChatIntent] LLM 判定失败，回退: {}", e.getMessage());
            return null;
        }
    }

    /** 从 LLM 响应中提取 JSON（容忍 ```json 代码块与前后噪声） */
    private static String extractJson(String response) {
        return com.travel.common.util.AgentOutputUtils.extractJson(response);
    }

    /** LLM JSON 反序列化中间对象 */
    private record IntentRaw(String intent) {
    }
}