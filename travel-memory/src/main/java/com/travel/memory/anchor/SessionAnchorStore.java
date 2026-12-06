package com.travel.memory.anchor;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.common.entity.chat.ChatSession;
import com.travel.common.prompt.Markers;
import com.travel.memory.repository.ChatSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import com.travel.common.util.JsonUtils;

/**
 * M23（E1）：会话锚定集合存储与【锚定行程】段渲染。
 *
 * <p>存储：{@code t_chat_session.anchored_itinerary_ids}（JSON 数组文本）——
 * 用途仅为恢复（刷新/跨端标签行回读）与"可选规划为空"的服务端判定；
 * <b>消息处理时的注意力真相永远来自消息内快照</b>（per-turn truth，见 ChatMessageRequest.anchoredItineraryIds）。</p>
 *
 * <p>brief 渲染：attractions 名单截断 {@code travel.chat.anchor.brief-max-attractions=12}；
 * 已删除行程在渲染时跳过（锚定自愈，§1.7）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionAnchorStore {

    private static final TypeReference<List<Long>> IDS_TYPE = new TypeReference<>() {
    };

    private final ChatSessionMapper chatSessionMapper;
    private final ItineraryBriefPort itineraryBriefPort;
    private final ObjectMapper objectMapper = JsonUtils.getMapper();

    @Value("${travel.chat.anchor.brief-max-attractions:12}")
    private int briefMaxAttractions;

    /**
     * 审计修正（2026-12-06）：删除联动把某会话的锚定清空时打的"跨轮标记"。行程删除与下一轮聊天不在同一请求，
     * 同一轮内两次读锚定永远读不出"曾有锚定"，anchorCleared 因此从未发射过。标记一次性消费
     * （下一轮聊天读到即清），24 小时过期。进程内——多实例部署下只有执行清理的实例可见（跨实例需落 Redis，已登记）。
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> clearedByDelete =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 删除联动清空某会话锚定时调用（见 removeItineraryFromUserAnchors）。 */
    public void markClearedByDelete(String sessionId) {
        if (sessionId != null) {
            clearedByDelete.put(sessionId, System.currentTimeMillis());
        }
    }

    /** 一次性消费"锚定被删除联动清空"标记；过期或不存在=false。 */
    public boolean consumeClearedByDelete(String sessionId) {
        Long at = sessionId == null ? null : clearedByDelete.remove(sessionId);
        return at != null && System.currentTimeMillis() - at <= java.util.concurrent.TimeUnit.HOURS.toMillis(24);
    }

    /** 读取锚定集合（列空/JSON 非法 → 空列表，不抛错）。 */
    public List<Long> getAnchors(String sessionId) {
        ChatSession session = chatSessionMapper.selectOne(
                new QueryWrapper<ChatSession>().eq("session_id", sessionId));
        if (session == null || session.getAnchoredItineraryIds() == null
                || session.getAnchoredItineraryIds().isBlank()) {
            return List.of();
        }
        try {
            List<Long> ids = objectMapper.readValue(session.getAnchoredItineraryIds(), IDS_TYPE);
            return ids == null ? List.of() : ids;
        } catch (Exception e) {
            log.warn("[Anchor] 锚定集合解析失败（按空处理）: sessionId={}", sessionId);
            return List.of();
        }
    }

    /**
     * 全量替换锚定集合（PUT 语义幂等）；逐项经 briefOf 校验归属，
     * 非本人/不存在的行程自动剔除（自愈）；返回实际生效集合。
     */
    public List<Long> replaceAnchors(Long userId, String sessionId, List<Long> requested) {
        List<Long> valid = new ArrayList<>();
        if (requested != null) {
            for (Long id : requested) {
                if (id != null && itineraryBriefPort.briefOf(userId, id).isPresent() && !valid.contains(id)) {
                    valid.add(id);
                }
            }
        }
        String json;
        try {
            json = valid.isEmpty() ? null : objectMapper.writeValueAsString(valid);
        } catch (Exception e) {
            log.warn("[Anchor] 锚定集合序列化失败（按清空处理）: {}", e.getMessage());
            json = null;
        }
        // S-E5（P3 收尾）：值不变跳过 UPDATE（消除同值重复写；changed 才落库）
        ChatSession current = chatSessionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChatSession>()
                        .eq("session_id", sessionId));
        if (current != null
                && java.util.Objects.equals(current.getAnchoredItineraryIds(), json)) {
            log.debug("[Anchor] 锚定集合未变化，跳过 UPDATE: sessionId={}", sessionId);
            return valid;
        }
        int updated = chatSessionMapper.update(null, new UpdateWrapper<ChatSession>()
                .eq("session_id", sessionId)
                .set("anchored_itinerary_ids", json));
        if (updated == 0) {
            log.warn("[Anchor] 锚定写入 0 行（会话不存在？）: sessionId={}", sessionId);
        }
        return valid;
    }

    /**
     * CN-B3a：判定循环抽取——返回锚定集合包含该行程的会话 id 列表
     * （B3b 删除联动切片清理消费；精确解析语义与 removeItineraryFromUserAnchors 同源，
     * 禁字符串 contains：id=1 不误中 11）。解析失败会话跳过（与原判定一致）。
     */
    public List<String> findSessionsAnchoring(Long userId, Long itineraryId) {
        if (userId == null || itineraryId == null) {
            return List.of();
        }
        List<ChatSession> sessions = chatSessionMapper.selectList(
                new QueryWrapper<ChatSession>().eq("user_id", userId));
        List<String> hits = new ArrayList<>();
        for (ChatSession session : sessions) {
            List<Long> ids = parseAnchorIds(session);
            if (ids != null && ids.contains(itineraryId)) {
                hits.add(session.getSessionId());
            }
        }
        return hits;
    }

    /** CN-B3a：判定件抽取——解析 anchored_itinerary_ids（失败 WARN 返回 null，语义同原循环）。 */
    private List<Long> parseAnchorIds(ChatSession session) {
        String raw = session.getAnchoredItineraryIds();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(raw, IDS_TYPE);
        } catch (Exception e) {
            log.warn("[Anchor] 锚定集合解析失败，删除联动跳过: sessionId={}", session.getSessionId());
            return null;
        }
    }

    /**
     * CE-C2（D3）：行程删除联动清理——遍历该用户全部会话，anchored_itinerary_ids 数组
     * 经 Jackson 精确解析（禁字符串 contains：id=1 不误中 11），剔除该行程后回写；
     * 空集写 null（R3-5：列 json NULLABLE，写 null 合法）。返回被清理的会话数。
     * 消费侧读时自愈（replaceAnchors 过滤面）仍兜底。CN-B3a：解析判定委托 parseAnchorIds。
     */
    public int removeItineraryFromUserAnchors(Long userId, Long itineraryId) {
        if (userId == null || itineraryId == null) {
            return 0;
        }
        List<ChatSession> sessions = chatSessionMapper.selectList(
                new QueryWrapper<ChatSession>().eq("user_id", userId));
        int cleaned = 0;
        for (ChatSession session : sessions) {
            List<Long> ids = parseAnchorIds(session);
            if (ids == null || !ids.contains(itineraryId)) {
                continue;
            }
            List<Long> remaining = ids.stream()
                    .filter(i -> !java.util.Objects.equals(i, itineraryId))
                    .toList();
            String json;
            try {
                json = remaining.isEmpty() ? null : objectMapper.writeValueAsString(remaining);
            } catch (Exception e) {
                log.warn("[Anchor] 锚定集合序列化失败，删除联动按清空处理: sessionId={}", session.getSessionId());
                json = null;
            }
            chatSessionMapper.update(null, new UpdateWrapper<ChatSession>()
                    .eq("session_id", session.getSessionId())
                    .set("anchored_itinerary_ids", json));
            if (json == null) {
                markClearedByDelete(session.getSessionId());   // 该会话锚定被清空
            }
            cleaned++;
        }
        if (cleaned > 0) {
            log.info("[Anchor] 行程删除联动清理锚定: userId={}, itineraryId={}, sessions={}",
                    userId, itineraryId, cleaned);
        }
        return cleaned;
    }

    /** 渲染【锚定行程】段（无锚定或全部自愈剔除 → 空串=不注入）。 */
    public String renderSection(Long userId, List<Long> anchorIds) {
        if (anchorIds == null || anchorIds.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Markers.ANCHORED_ITINERARIES).append('\n');
        boolean any = false;
        for (Long id : anchorIds) {
            var brief = itineraryBriefPort.briefOf(userId, id);
            if (brief.isEmpty()) {
                continue;
            }
            var b = brief.get();
            if (any) {
                sb.append('\n');
            }
            sb.append("- 行程#").append(b.id()).append("《").append(b.title()).append("》");
            if (b.destination() != null) {
                sb.append(" 目的地:").append(b.destination());
            }
            if (b.days() != null) {
                sb.append(" 天数:").append(b.days());
            }
            if (b.budget() != null) {
                sb.append(" 预算:").append(b.budget());
            }
            if (b.party() != null) {
                sb.append(" 同行:").append(b.party());
            }
            sb.append(" 当前版本:v").append(b.version() == null ? 1 : b.version());
            if (b.attractionNames() != null && !b.attractionNames().isEmpty()) {
                List<String> names = b.attractionNames().size() > briefMaxAttractions
                        ? b.attractionNames().subList(0, briefMaxAttractions)
                        : b.attractionNames();
                sb.append(" 景点:").append(String.join("、", names));
            }
            any = true;
        }
        return any ? sb.toString() : "";
    }
}
