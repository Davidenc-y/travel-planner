package com.travel.domain.pipeline;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/** CJ-B5（设计A阶段三）：按 order 升序 + enabled() 过滤执行八步。
 *  等价律：编排路径产物必须与旧串调逐字节等价（OrderEquivalenceTest 锁定）；异常（Guard deny 等）
 *  即整轮中止。execute 返回新上下文（wither 链），编排器逐步传递；R4 落包=chat-domain（同八步实现类）。
 *  接线披露（CJ-B5）：默认关 travel.chat.pipeline-orchestrator.enabled: false=行为不变——
 *  键消费面=run() 门控（false=原 ctx 直通，构造保证）；生产串调点分散三处
 *  （ChatServiceImpl/StreamPreparer/StreamOrchestrationCoordinator），调用点翻转=审计段
 *  等价双跑后（待审计清单#6 B5+P），本单元不触碰三串调点。 */
@Component
public class ChatPipelineOrchestrator {

    private final List<ChatPipelineStep> steps; // 构造注入，按 order 排序一次
    private final boolean enabled;

    public ChatPipelineOrchestrator(List<ChatPipelineStep> steps,
                                    @Value("${travel.chat.pipeline-orchestrator.enabled:false}") boolean enabled) {
        this.steps = steps.stream().sorted(Comparator.comparingInt(ChatPipelineStep::order)).toList();
        this.enabled = enabled;
    }

    /** 编排执行：enabled=false（默认）=原 ctx 直通（行为不变）；开启后逐步传递
     *  （每步 return ctx.withXxx(...) 或原 ctx〔中断/无产出〕），enabled() 关的步跳过。 */
    public ChatPipelineContext run(ChatPipelineContext ctx) {
        if (!enabled) {
            return ctx;
        }
        ChatPipelineContext cur = ctx;
        for (ChatPipelineStep s : steps) {
            if (!s.enabled()) continue;
            cur = s.execute(cur); // 每步 return ctx.withXxx(...) 或原 ctx（中断/无产出）
        }
        return cur;
    }

    /** CK-B2a：相位执行——prepare 相=order∈[fromOrder,toOrderInclusive]（现 1..2），
     *  stream 相=其余（3..8）。enabled=false（默认）=直通原 ctx（行为不变）。
     *  步过滤=order 区间交 enabled()；等价律引用同 run()（OrderEquivalenceTest）。 */
    public ChatPipelineContext run(ChatPipelineContext ctx, int fromOrder, int toOrderInclusive) {
        if (!enabled) return ctx;
        ChatPipelineContext cur = ctx;
        for (ChatPipelineStep s : steps) {
            if (s.order() < fromOrder || s.order() > toOrderInclusive || !s.enabled()) continue;
            cur = s.execute(cur);
        }
        return cur;
    }

    /** CK-B2b：编排器只读门面——双路径宿主分支判定（true=orchestrator 相位分支，
     *  false=旧串调分支逐字保留）。 */
    public boolean isEnabled() {
        return enabled;
    }
}
