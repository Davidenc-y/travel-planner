package com.travel.domain.workflow;

import com.travel.common.config.ChatIntent;

import java.util.Optional;

/**
 * M13-2b：行程版本回写端口（chat-domain 定义，planning 模块实现注入）。
 *
 * <p>CM-B2a（FV-2）：自 {@code com.agentic.framework.workflow.support} 迁回业务侧——
 * 框架端口签名业务化（业务类型参数演进空间）在业务侧才合法；框架内零消费点
 * （grep-close 实锚），纯迁移零行为变化。沿用
 * {@link com.travel.domain.workflow.ArtifactConflictPort} 中立端口范式
 * （该端口仍居框架，E3 迁移时同步改），避免 chat-domain 反向依赖宿主规划模块。
 * 回写失败一律静默降级（观测优先，不阻断回答）。</p>
 */
public interface ArtifactSyncPort {

    /**
     * 规划/REFINE 成功后同步行程资产：
     * ① 会话已关联行程 → REFINE 终态回写（updateCompleted，自动建版 + diff）；
     * ② 未关联且 create-on-chat 开启 → 从用户输入解析元数据创建新行程。
     *
     * @return 关联/新建的 itineraryId；无可回写/解析失败/异常 → Optional.empty()
     */
    Optional<Long> syncAfterPlanning(Long userId, String sessionId,
                                     String userInput, String routePlanJson,
                                     String budgetJson, String clientRequestId);

    /**
     * S-D0（A 案，2026-09-21 审计实施）：5 参旧签名默认委托 6 参（clientRequestId=null
     * → 实现方自行生成），既有调用方与直构测试零改动。
     */
    default Optional<Long> syncAfterPlanning(Long userId, String sessionId,
                                             String userInput, String routePlanJson,
                                             String budgetJson) {
        return syncAfterPlanning(userId, sessionId, userInput, routePlanJson, budgetJson, null);
    }

    /**
     * CM-B2b：带意图重载（default 委托旧 6 参=其余实现零改动；intent=null=不守门）。
     * 守门语义由实现方承载（仅 refine 覆写分支判定，防无 intent 硬守门误伤 REFINE）。
     */
    default Optional<Long> syncAfterPlanning(Long userId, String sessionId,
                                             String userInput, String routePlanJson,
                                             String budgetJson, String clientRequestId,
                                             ChatIntent intent) {
        return syncAfterPlanning(userId, sessionId, userInput, routePlanJson, budgetJson, clientRequestId);
    }

    /**
     * S-D0：按 clientRequestId 反查行程 id（回写"超时后查再决"通道，只读）。
     * 默认 empty；planning 实现查库，webflux 桥实现经 HTTP 查询端点。
     */
    default Optional<Long> findItineraryIdByClientRequestId(String clientRequestId) {
        return Optional.empty();
    }

    /**
     * CN-B3d：按会话查行程 id 列表（REFINE 有效目标门端口1）。default 返回 null=
     * 端口未提供该能力（调用方按"缺失"fail-open 放行）；ItineraryVersionPortImpl 覆写实值。
     */
    default java.util.List<Long> findSessionItineraryIds(String sessionId) {
        return null;
    }
}
