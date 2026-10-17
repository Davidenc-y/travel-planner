package com.agentic.framework.rag.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.util.List;

/**
 * BU-9a（R35 八字段枚举定版）：RAG 检索结果中立基类——通用检索结果面八字段：
 * docId/title/snippet/score/source/sourceDate/imageUrl/keywords。
 * 业务富化字段（城市/票价/评分等旅游语义）留业务子类继承（继承天然扁平序列化，
 * 对外 JSON 形态与组合方案相比零嵌套风险）。
 */
@Data
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class RagResult {

    /** 文档 ID */
    private String docId;

    /** 标题 */
    private String title;

    /** 摘要 */
    private String snippet;

    /** 融合后得分 */
    private double score;

    /** 检索来源 */
    private String source;

    /** 来源日期 */
    private String sourceDate;

    /** 图片 URL */
    private String imageUrl;

    /** 关键词标签 */
    private List<String> keywords;
}
