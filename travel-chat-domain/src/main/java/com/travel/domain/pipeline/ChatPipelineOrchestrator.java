package com.travel.domain.pipeline;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/** CJ-B5（设计A阶段三）：按 order 升序 + enabled() 过滤执行八步。
 *  等价律：编排路径产物与旧串调逐字节等价（OrderEquivalenceTest 锁定）；异常（Guard deny 等）
 *  即整轮中止。execute 返回新上下文（wither 链），编排器逐步传递；R4 落包=chat-domain（同八步实现类）。
 *  CX-H10：旧串调回退分支已删除，编排器是唯一执行路径——
 *  {@code travel.chat.pipeline-orchestrator.enabled} 缺省 true；显式 false 不再是可运行形态，启动即拒。 */
@Component
public class ChatPipelineOrchestrator {

    private final List<ChatPipelineStep> steps; // 构造注入，按 order 排序一次
    private final boolean enabled;

    public ChatPipelineOrchestrator(List<ChatPipelineStep> steps,
                                    @Value("${travel.chat.pipeline-orchestrator.enabled:true}") boolean enabled) {
        this.steps = steps.stream().sorted(Comparator.comparingInt(ChatPipelineStep::order)).toList();
        this.enabled = enabled;
    }

    /** CX-H10：显式 false 拒启——旧分支已删除，必须启用编排器（缺省 true 不受影响）。 */
    @PostConstruct
    void requireEnabled() {
        if (!enabled) {
            throw new IllegalStateException("travel.chat.pipeline-orchestrator.enabled=false 不再受支持："
                    + "旧分支已删除，必须启用编排器（删除该键或置为 true）");
        }
    }

    /** 编排执行：逐步传递（每步 return ctx.withXxx(...) 或原 ctx〔中断/无产出〕），enabled() 关的步跳过。 */
    public ChatPipelineContext run(ChatPipelineContext ctx) {
        ChatPipelineContext cur = ctx;
        for (ChatPipelineStep s : steps) {
            if (!s.enabled()) continue;
            cur = s.execute(cur); // 每步 return ctx.withXxx(...) 或原 ctx（中断/无产出）
        }
        return cur;
    }

    /** CK-B2a：相位执行——prepare 相=order∈[fromOrder,toOrderInclusive]（现 1..2），
     *  stream 相=其余（3..8）。步过滤=order 区间交 enabled()；等价律引用同 run()（OrderEquivalenceTest）。 */
    public ChatPipelineContext run(ChatPipelineContext ctx, int fromOrder, int toOrderInclusive) {
        ChatPipelineContext cur = ctx;
        for (ChatPipelineStep s : steps) {
            if (s.order() < fromOrder || s.order() > toOrderInclusive || !s.enabled()) continue;
            cur = s.execute(cur);
        }
        return cur;
    }
}
