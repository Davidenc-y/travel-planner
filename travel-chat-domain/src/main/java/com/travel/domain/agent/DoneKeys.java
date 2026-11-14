package com.travel.domain.agent;

/**
 * CN-F1：业务侧 doneExtras 键名常量单源（框架 ChatStreamResult.itineraryId() 退役后，
 * doneExtras("itineraryId") 的 JSON 路径消费键名由业务侧持有）。
 *
 * <p>键值="itineraryId"（T-2 契约键不变——SSE done 帧/JSON 路径字节面不变）。</p>
 */
public final class DoneKeys {

    public static final String ITINERARY_ID = "itineraryId";

    private DoneKeys() {
    }
}
