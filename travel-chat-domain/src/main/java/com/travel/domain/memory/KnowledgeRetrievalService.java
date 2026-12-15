package com.travel.domain.memory;

/**
 * KnowledgeRetrievalService 公共契约（AD-2b 接口化）。
 *
 * <p>实现见 {@link KnowledgeRetrievalServiceImpl}（@Service 在 Impl）；
 * 公有方法签名逐字提取（零语义变更）。</p>
 */
public interface KnowledgeRetrievalService {

    /** RAG 检索候选 JSON（query→检索/降级路径，retrieve 主入口）。 */
    String retrieveCandidates(String query, int topK);

    /** CY-A5b：探索面三参——exploratory=true 且规划态可并入城市级确定性候选（false=旧行为）。 */
    String retrieveCandidates(String query, int topK, boolean exploratory);

    /**
     * CN-D1b：约束参数检索（precise-constraint 面）——spec 非空且 present 时经 Port
     * searchWithConstraints 传参（filter/abstain/degrade 全复用=语义零分叉）；
     * spec=null 或非 present=委托无参主入口。
     * CO-D1（2026-11-15）：freeOnly 传输落点已接通（Port 面第十参）——supersede 下方
     * CN-D1b 过渡裁定"Port 面无 freeOnly 参数位=无传输落点，语义由 QU freeOnly 承接"
     * （传输参数=确定性 ES term 面承载精确过滤；QU 语义面非确定性不可承载精确过滤）。
     */
    String retrieveCandidatesWithConstraints(String query, int topK,
                                             com.travel.domain.constraint.ConstraintSpec spec);
}
