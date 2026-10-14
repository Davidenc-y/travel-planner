package com.travel.domain.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * BS-6a：RAG 检索跨服务契约 DTO（knowledge /api/v1/rag/search 响应项强类型）。
 *
 * <p>18 键全集=R4/R6 冻结集（含 {@code title} 不含 {@code name}——name 是
 * KnowledgeRetrievalServiceImpl 中间层 title→name 转换产物，非服务端键）。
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
        String conflictNote) {
}
