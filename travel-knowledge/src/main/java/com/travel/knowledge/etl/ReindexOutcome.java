package com.travel.knowledge.etl;

/**
 * CV-B1：重索引三态（原 boolean 把"目标不存在"与"失败"同压 false——消费端无法区分
 * 幂等 ACK 与失败重投）。REINDEXED=已重索引；TARGET_MISSING=目标景点已不存在（幂等
 * 视为已处理）；FAILED=ETL 失败（消费端不 ACK 留待重投/超限转 DEAD）。
 */
public enum ReindexOutcome {
    REINDEXED, TARGET_MISSING, FAILED
}
