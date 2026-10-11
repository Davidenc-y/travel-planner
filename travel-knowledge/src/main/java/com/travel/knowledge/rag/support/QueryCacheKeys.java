package com.travel.knowledge.rag.support;

import com.travel.knowledge.rag.model.QueryIntent;

import java.util.List;

/**
 * 查询缓存键构建器（BK-1c 自框架 QueryTtlCache.buildKey 逐字下沉——R18"键名知识下沉
 * knowledge 侧组装"条款：意图快照（rawQuery / 排序 keywords / type / freeOnly）+ 策略
 * + topK 全语义入参，防不同 topK/类型约束间的错误命中）。
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class QueryCacheKeys {

    private QueryCacheKeys() {
    }

    /**
     * 生成规范化缓存键：策略 + 城市 + 意图快照 + topK（逻辑自框架逐字搬移，语义零漂移）。
     */
    public static String buildKey(String ragType, QueryIntent intent, int topK) {
        String type = ragType == null ? "auto" : ragType.trim().toLowerCase();
        String city = intent == null || intent.city() == null ? "" : intent.city().trim().toLowerCase();
        String raw = intent == null || intent.rawQuery() == null ? "" : intent.rawQuery().trim().toLowerCase();
        List<String> keywords = intent == null || intent.keywords() == null
                ? List.of() : intent.keywords().stream()
                .map(k -> k == null ? "" : k.trim().toLowerCase())
                .sorted()
                .toList();
        String intentType = intent == null || intent.type() == null ? "" : intent.type().trim().toLowerCase();
        boolean freeOnly = intent != null && intent.freeOnly();
        return type + '|' + city + '|' + raw + '|' + intentType + '|' + freeOnly + '|'
                + String.join(",", keywords) + '|' + topK;
    }
}
