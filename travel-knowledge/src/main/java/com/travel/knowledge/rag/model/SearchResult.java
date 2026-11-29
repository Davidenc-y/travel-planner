package com.travel.knowledge.rag.model;

import com.agentic.framework.rag.model.RagResult;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

/**
 * RAG 检索结果 DTO。
 *
 * <p>BU-9a（R35）：八字段通用面（docId/title/snippet/score/source/sourceDate/
 * imageUrl/keywords）继承框架 {@link RagResult} 基类；本类只承载旅游富化字段。
 * 继承天然扁平序列化=对外 JSON 形态零变化；SearchResultDTO 18 键映射链不动
 * （分表契约冻结㊿⁺）。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
@Data
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
@SuperBuilder
@NoArgsConstructor
public class SearchResult extends RagResult {

    /** MR-B1：低置信标记（rerank 阈值门控 gated 时置 true；NON_NULL 保证门控关时响应体逐字节等价，E-33） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean lowConfidence;

    /** AF-1a：hard 级低置信标记（topScore &lt; gate-hard-threshold；注入 hard-filter 态唯一丢弃依据；NON_NULL 同 lowConfidence 保门控关时字节等价，E-33） */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean hardLowConfidence;

    /**
     * CU-6（遗留 #25）：名称精确/包含式命中标记（ExactMatchBoostRule 命中时置 true）。
     * 仅供 {@code CandidateQualityFilter} 截断排序消费——质量过滤器按"融合分×质量加权"
     * 重排后才截断，仅调整列表顺序对它无效，须让命中在排序键上生效。
     * {@code @JsonIgnore}：纯内部排序信号，不进对外 JSON（SearchResultDTO 18 键分表契约冻结）。
     * {@code exclude} 于 equals/hashCode：排序信号不参与"两个结果是否相同"的判定——
     * CandidateQualityFilter 的并列裁决用 {@code pool::indexOf}（依赖 equals），字段须稳定。
     */
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private Boolean exactMatch;

    /**
     * CV-E1：rerank 相关分（DashScope relevance_score 回填；仅进程内排序用瞬态字段）。
     * {@code @JsonIgnore}：不进对外 JSON（SearchResultDTO 18 键分表契约冻结）；
     * {@code exclude} 于 equals/hashCode：排序信号不参与相等判定（exactMatch 同律）。
     */
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private Double rerankScore;

    // ===== M8-1：结构化事实字段（由 AttractionEnricher 从 MySQL t_attraction 补全）=====
    // null 语义约定（全链统一，M8-2/3/4 依赖）：字段为 null 表示知识库无此数据
    //（触发 M8-4 联网兜底判定）；禁止使用空字符串（enricher 统一转换为 null）。

    /** 城市 */
    private String city;

    /** 区/县（CJ-A3：判分上下文 district 端到端透出链第一跳，与 city 同源自 t_attraction；null=库无此数据，M8 null 语义同族） */
    private String district;

    /** 类型：CULTURE/NATURE/FOOD/SHOPPING/FAMILY/LEISURE */
    private String type;

    /** 详细地址 */
    private String address;

    /** 开放时间（如 "09:00-17:00"；库内为空时为 null） */
    private String openHours;

    /** 门票价格（元；null=未知，免费由 freeEntry 表达） */
    private Double ticketPrice;

    /** 是否免费 */
    private Boolean freeEntry;

    /** CM-F3：约束过滤计数（请求级逐项承载；NON_NULL=无约束请求字节等价，E-33 同律）。 */
    @com.fasterxml.jackson.annotation.JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer constraintFilteredBefore;

    @com.fasterxml.jackson.annotation.JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer constraintFilteredAfter;

    @com.fasterxml.jackson.annotation.JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer constraintFilteredUnknown;

    /** 评分 0-5 */
    private Double rating;

    /** 推荐游玩时长（如 "3-4小时"） */
    private String recommendedDuration;

    /** 数据源（amap/manual/enrich；M8-4 后可含 web_enrich） */
    private String dataSource;

    /** RK-8：确定性冲突检测提示（可空；null=零行为，检测开关 conflict-detect-enabled 控制写入） */
    private String conflictNote;
}
