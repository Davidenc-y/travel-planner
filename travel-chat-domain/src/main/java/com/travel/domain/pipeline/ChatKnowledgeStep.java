package com.travel.domain.pipeline;

import com.travel.domain.memory.SessionContextChunker;
import com.travel.domain.memory.SessionKnowledgeWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * M3-13：MessagePipeline 步骤 4「知识」。
 * 用户消息的会话知识切片 + 异步写入从 ChatService 抽出为独立可测步骤。
 */
@Component
@RequiredArgsConstructor
public class ChatKnowledgeStep implements ChatPipelineStep {

    /** B3.2：步骤顺序——M3-13 步骤 4「知识」（依据 R7-pipeline-mapping 现发送链步骤序 4，ChatService :476）。 */
    static final int STEP_ORDER = 4;

    @Override
    public int order() {
        return STEP_ORDER;
    }

    private final SessionContextChunker sessionContextChunker;
    private final SessionKnowledgeWriter sessionKnowledgeWriter;

    /**
     * 约束/反馈类消息 → 切片 → 异步写入会话知识（幂等；失败不影响主流程）。
     */
    public void writeUserMessageAsync(String sessionId, String message) {
        sessionKnowledgeWriter.writeAsync(sessionId,
                sessionContextChunker.chunkUserMessage(sessionId, message));
    }

    /** CJ-B4 收编锚（轮一）：管线统一入口——委托 writeUserMessageAsync（原方法保持 public
     *  不降级，编排器翻 true 后降级=CK）；异步句柄入 attributes("knowledgeWriteHandle")。
     *  CK-B6（K-14 清偿）：真句柄承载——完成=本批切片 ES 写入落定（成功或失败；
     *  失败已内吞=恒正常完成）。 */
    @Override
    public ChatPipelineContext execute(ChatPipelineContext ctx) {
        java.util.concurrent.CompletableFuture<?> handle = sessionKnowledgeWriter.writeAsync(
                ctx.sessionId(), sessionContextChunker.chunkUserMessage(ctx.sessionId(), ctx.message()));
        java.util.Map<String, Object> attrs = new java.util.HashMap<>(ctx.attributes());
        attrs.put("knowledgeWriteHandle", handle);
        return ctx.withAttributes(attrs);
    }
}
