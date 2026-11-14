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

    /**
     * CN-D1b：约束参数检索（precise-constraint 面）——spec 非空且 present 时经 Port
     * searchWithConstraints 传参（filter/abstain/degrade 全复用=语义零分叉）；
     * spec=null 或非 present=委托无参主入口。
     * freeOnly 悬空披露（02 逐字）：Port 面无 freeOnly 参数位=无传输落点，
     * 语义由 QU freeOnly 承接。
     */
    String retrieveCandidatesWithConstraints(String query, int topK,
                                             com.travel.domain.constraint.ConstraintSpec spec);
}
