package com.travel.planning.service.writeback;

/** CJ-C2（R7 补白名单①）：writeback 信封业务键常量——字段名保持现值不变（Redis hash
 *  兼容），仅组装点自框架 WritebackDlqStore 迁回业务侧（框架信封 schema=宿主定义）。
 *  勘误披露：方案文本常量名"ITENERARY_ID"为笔误，实际字段值=itineraryId，常量名按
 *  正确拼写 ITINERARY_ID 落形。 */
public final class WritebackEventFields {

    private WritebackEventFields() {
    }

    public static final String SESSION_ID = "sessionId";

    public static final String ITINERARY_ID = "itineraryId";

    public static final String CONTENT = "content";
}
