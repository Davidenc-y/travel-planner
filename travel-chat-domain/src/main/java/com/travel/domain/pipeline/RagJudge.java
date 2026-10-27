package com.travel.domain.pipeline;

import com.travel.common.util.AgentOutputUtils;
import com.travel.common.util.JsonUtils;
import com.travel.memory.knowledge.RagQualityCounters;
import com.travel.memory.prompt.PromptTemplates;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * M4-5a：在线相关性 Judge（planning 注入侧，默认关）。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>用 {@code lightModel}（qwen-flash）<b>单次调用</b>合并判定两段注入内容
 *       （【会话知识参考】与【知识库候选景点】）与当前消息的相关性，避免两次 LLM 往返；</li>
 *   <li><b>fail-open</b>：任何异常 / 超时 / JSON 解析失败一律返回"两段均相关"（放行），
 *       保证 Judge 只做减法（剔除噪声）不做加法（丢上下文）；</li>
 *   <li>判定包在 {@link CompletableFuture#orTimeout}（虚拟线程）内，超时毫秒数由
 *       {@link RagJudgeProperties#getTimeoutMs()} 控制，超时即放行；</li>
 *   <li>CE-A4：fail-open（判定失败/超时/解析失败）路径计入 {@link RagQualityCounters}
 *       recordJudgeFallback（judgefallback 日计数，admin rag-quality 端点聚合）；</li>
 *   <li>prompt 模板外置 {@code prompts/rag_judge_relevance.st}（M3-20 风格，
 *       调用方 {@code .formatted(...)} 填充）；输入段做长度截断，控制轻模型时延。</li>
 * </ul>
 */
@Slf4j
@Component
public class RagJudge implements com.agentic.framework.rag.judge.ContextRelevanceJudge {

    /** 单段注入内容的截断上限（字符），控制轻模型单次调用时延（骨架逐段+输入同式截断） */
    private static final int SEGMENT_MAX_CHARS = 4000;

    /** fail-open 兜底结果：两段均相关（放行） */
    public static final JudgeResult FAIL_OPEN = new JudgeResult(true, true, true);

    private final ChatModel lightModel;
    private final PromptTemplates promptTemplates;
    private final RagJudgeProperties properties;
    private final RagQualityCounters qualityCounters;

    public RagJudge(@Qualifier("lightModel") ChatModel lightModel,
                    PromptTemplates promptTemplates,
                    RagJudgeProperties properties,
                    RagQualityCounters qualityCounters) {
        this.lightModel = lightModel;
        this.promptTemplates = promptTemplates;
        this.properties = properties;
        this.qualityCounters = qualityCounters;
    }

    /**
     * 判定两段注入内容与当前消息的相关性（单次 LLM 合并判定）。
     *
     * @param message        用户当前消息
     * @param sessionContext 会话知识参考段（可为空串）
     * @param candidates     知识库候选景点段（JSON 串，可为 "[]"）
     * @return 判定结果；任何失败/超时返回 {@link #FAIL_OPEN}（fail-open 放行）
     */
    public JudgeResult judge(String message, String sessionContext, String candidates) {
        long start = System.currentTimeMillis();
        // BZ-1f（R2-4）：3 参业务签名冻结——桥经 SPI 骨架 judgeSafely（虚拟线程/超时/
        // fail-open/逐段截断收敛框架），segments=[sessionContext, candidates] 二元映射
        Verdict verdict = judgeSafely(message, List.of(sessionContext, candidates));
        if (verdict.fallback()) {
            qualityCounters.recordJudgeFallback();
            log.warn("[RagJudge] relevant=true/true, elapsedMs={}, fallback=true（判定失败/超时，放行）: {}",
                    System.currentTimeMillis() - start,
                    verdict.cause() == null ? null : verdict.cause().getMessage());
            return FAIL_OPEN;
        }
        log.info("[RagJudge] relevant={}/{}, elapsedMs={}, fallback=false",
                verdict.relevance()[0], verdict.relevance()[1], System.currentTimeMillis() - start);
        return new JudgeResult(verdict.relevance()[0], verdict.relevance()[1], false);
    }

    /** 判定超时（实现持键；骨架取 max(1, 值)=原语义）。 */
    @Override
    public long timeoutMs() {
        return Math.max(1, properties.getTimeoutMs());
    }

    /** 单段截断上限（骨架逐段+输入同式截断）。 */
    @Override
    public int segmentMaxChars() {
        return SEGMENT_MAX_CHARS;
    }

    /** SPI 桥：segments=[sessionContext, candidates]——prompt 双字段单次 LLM 合并判定。 */
    @Override
    public boolean[] judge(String input, List<String> segments) {
        String prompt = promptTemplates.ragJudgeRelevance().formatted(
                input, segments.get(0), segments.get(1));
        String response = lightModel.call(prompt);
        String json = AgentOutputUtils.extractJson(response);
        JudgeRaw raw = JsonUtils.fromJson(json, JudgeRaw.class);
        if (raw == null || raw.sessionKnowledgeRelevant() == null || raw.attractionCandidatesRelevant() == null) {
            throw new IllegalStateException("Judge 输出无法解析: " + response);
        }
        return new boolean[]{raw.sessionKnowledgeRelevant(), raw.attractionCandidatesRelevant()};
    }

    /** 判定结果：两段是否相关 + fallback 标记（true=fail-open 放行，非模型判定）。 */
    public record JudgeResult(boolean sessionKnowledgeRelevant,
                              boolean attractionCandidatesRelevant,
                              boolean fallback) {
    }

    /** LLM JSON 反序列化中间对象（字段缺失视为解析失败走 fail-open） */
    private record JudgeRaw(Boolean sessionKnowledgeRelevant, Boolean attractionCandidatesRelevant) {
    }
}
