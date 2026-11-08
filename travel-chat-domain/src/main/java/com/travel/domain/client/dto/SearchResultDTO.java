package com.travel.domain.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * BS-6a：RAG 检索跨服务契约 DTO（knowledge /api/v1/rag/search 响应项强类型）。
 *
 * <p>18 键全集=R4/R6 冻结集（含 {@code title} 不含 {@code name}——name 是
 * KnowledgeRetrievalServiceImpl 中间层 title→name 转换产物，非服务端键）。
 * CJ-A3：新增第 19 键 {@code district}（区/县，判分上下文端到端透出，追加在 city 之后）；
 * Jackson 按名映射+全仓零 positional 构造（R3⑥ 实锚），既有消费方零影响。
 * {@code NON_NULL} 与服务端对齐：未填充组件不序列化。
 * {@code duration/cost/reason} 为冻结集内预留键（服务端当前零发送、恒 null
 * ——BS审计日志 轮 6 披露）。</p>
 *
 * <p>会话知识两方法（searchSessionContext/findSessionContextByPrefix）返回
 * 切片 schema（seq/content/createdAt/type），与本 DTO 异形——维持 Map 契约
 * （BS-6a 实锚裁决：三方法同型 DTO=建模错误）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SearchResultDTO(
        String docId,
        String title,
        String snippet,
        double score,
        Boolean lowConfidence,
        Boolean hardLowConfidence,
        String city,
        String district,
        String type,
        Double ticketPrice,
        Boolean freeEntry,
        String openHours,
        Double rating,
        String duration,
        String recommendedDuration,
        String dataSource,
        Double cost,
        String reason,
        String conflictNote,
        /** CM-F3：约束过滤计数（请求级计数逐项承载；null=无约束请求=字节等价面）。 */
        Integer constraintFilteredBefore,
        Integer constraintFilteredAfter,
        Integer constraintFilteredUnknown) {
}
