package com.travel.domain.service.chat;

import com.travel.common.dto.PreferenceTagsDTO;

import java.util.List;

/**
 * Z-4c：聊天轮次请求参数对象（收敛 sendMessage×4/prepareStream×3 伸缩重载）。
 *
 * <p>字段面=prepareStream 七参主方法的实参全集（sendMessage 六参面=preferences 恒 null
 * 的子集）；真实逻辑单点收敛至 {@code ChatService.sendMessage(ChatTurnRequest)} 与
 * {@code ChatService.prepareStream(ChatTurnRequest)}，旧伸缩签名已删除（CE-B2，
 * E-140 零调用方实证），全部收敛至 ChatTurnRequest。</p>
 */
public record ChatTurnRequest(
        Long userId,
        String sessionId,
        String message,
        String clientMessageId,
        String model,
        List<Long> anchorIds,
        PreferenceTagsDTO preferences) {

    /** 无偏好请求（sendMessage 六参面；锚定空集语义由调用点显式给 List.of() 或主方法兜底）。 */
    public static ChatTurnRequest of(Long userId, String sessionId, String message,
                                     String clientMessageId, String model, List<Long> anchorIds) {
        return new ChatTurnRequest(userId, sessionId, message, clientMessageId, model, anchorIds, null);
    }

    /** BO-3 协议族收敛：DTO 类型归业务持有——框架管道值中性化为 Map，边界转换单点在此。 */
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** 框架管道 Map → 业务 DTO（Jackson 容错，失败回 null=原管道降级语义）。 */
    public static PreferenceTagsDTO preferencesFromMap(java.util.Map<String, Object> map) {
        if (map == null) {
            return null;
        }
        try {
            return MAPPER.convertValue(map, PreferenceTagsDTO.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** 业务 DTO → 框架管道 Map（Jackson 容错，失败回 null=原管道降级语义）。 */
    public static java.util.Map<String, Object> preferencesToMap(PreferenceTagsDTO dto) {
        if (dto == null) {
            return null;
        }
        try {
            return MAPPER.convertValue(dto, java.util.Map.class);
        } catch (Exception e) {
            return null;
        }
    }
}
