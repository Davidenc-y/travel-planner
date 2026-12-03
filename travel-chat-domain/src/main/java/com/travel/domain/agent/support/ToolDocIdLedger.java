package com.travel.domain.agent.support;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * CW-J2：按 requestId 键控的工具检索 docId 台账（跨线程禁 ThreadLocal，仅键控并发）。
 * 工具调用处 {@link #append(String, Collection)}，budget/span 收尾处 {@link #drain(String)} 取出并清除。
 */
@Component
public class ToolDocIdLedger {

    /** CW 审计修复：容量硬上限（防止任何绕过正常出口的异常路径导致无界内存增长）。 */
    private static final int MAX_ENTRIES = 2048;

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<String>> byRequest = new ConcurrentHashMap<>();

    public void append(String requestId, Collection<String> docIds) {
        if (requestId == null || requestId.isBlank() || docIds == null || docIds.isEmpty()) {
            return;
        }
        if (byRequest.size() >= MAX_ENTRIES && !byRequest.containsKey(requestId)) {
            byRequest.clear();
        }
        CopyOnWriteArrayList<String> list = byRequest.computeIfAbsent(requestId, k -> new CopyOnWriteArrayList<>());
        for (String id : docIds) {
            if (id != null && !id.isBlank()) {
                list.add(id.trim());
            }
        }
    }

    /** 取出该 requestId 累计的工具 docId 并清除条目，避免内存残留。 */
    public List<String> drain(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return List.of();
        }
        CopyOnWriteArrayList<String> removed = byRequest.remove(requestId);
        return removed == null ? List.of() : List.copyOf(removed);
    }

    /** 观测用：当前未 drain 的请求数。 */
    public int size() {
        return byRequest.size();
    }
}
