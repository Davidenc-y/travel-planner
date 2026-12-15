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

    /** CY-A4：名字台账（与 docId 台账同构；appendNames 写入、peekNames 只读、drain 一并清除）。 */
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<String>> namesByRequest = new ConcurrentHashMap<>();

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

    /** CY-A4：追加工具检索命中的景点名（与 docId 台账同构；受 MAX_ENTRIES 上限约束）。 */
    public void appendNames(String requestId, java.util.Collection<String> names) {
        if (requestId == null || requestId.isBlank() || names == null || names.isEmpty()) {
            return;
        }
        if (namesByRequest.size() >= MAX_ENTRIES && !namesByRequest.containsKey(requestId)) {
            namesByRequest.clear();
        }
        CopyOnWriteArrayList<String> list = namesByRequest.computeIfAbsent(requestId, k -> new CopyOnWriteArrayList<>());
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                list.add(name.trim());
            }
        }
    }

    /** CY-A4：只读查看该 requestId 的景点名（不清除；drain 时一并清除）。 */
    public List<String> peekNames(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return List.of();
        }
        CopyOnWriteArrayList<String> list = namesByRequest.get(requestId);
        return list == null ? List.of() : List.copyOf(list);
    }

    /** 取出该 requestId 累计的工具 docId 并清除条目（含名字台账），避免内存残留。 */
    public List<String> drain(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return List.of();
        }
        CopyOnWriteArrayList<String> removed = byRequest.remove(requestId);
        namesByRequest.remove(requestId);
        return removed == null ? List.of() : List.copyOf(removed);
    }

    /** 观测用：当前未 drain 的请求数。 */
    public int size() {
        return byRequest.size();
    }
}
