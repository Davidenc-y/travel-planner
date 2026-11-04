package com.travel.common.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;

/**
 * JSON 工具类
 *
 * <p>封装 Jackson ObjectMapper，提供 toJson / fromJson / parseList 等便捷方法。</p>
 *
 * @author david_ency
 * @since 1.0-SNAPSHOT
 */
public final class JsonUtils {

    /** CK-E1（K-2）：MAPPER 收敛单源——委托框架 JsonOps.getMapper()（配置逐字同构：
     *  JavaTimeModule+WRITE_DATES_AS_TIMESTAMPS disabled+FAIL_ON_UNKNOWN_PROPERTIES false）。 */
    private static final ObjectMapper MAPPER = com.agentic.framework.core.util.JsonOps.getMapper();

    private JsonUtils() {
    }

    /**
     * 对象转 JSON 字符串（CK-E1：方法体委托 JsonOps.toJson，语义同构预检通过）
     */
    public static String toJson(Object obj) {
        return com.agentic.framework.core.util.JsonOps.toJson(obj);
    }

    /**
     * JSON 字符串转对象（CK-E1：方法体委托 JsonOps.fromJson，语义同构预检通过）
     */
    public static <T> T fromJson(String json, Class<T> clazz) {
        return com.agentic.framework.core.util.JsonOps.fromJson(json, clazz);
    }

    /**
     * JSON 字符串转 List
     */
    public static <T> List<T> parseList(String json, Class<T> elementType) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return MAPPER.readValue(json, MAPPER.getTypeFactory()
                    .constructCollectionType(List.class, elementType));
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON List 反序列化失败: " + e.getMessage(), e);
        }
    }

    /**
     * JSON 字符串转 TypeReference（支持泛型）
     */
    public static <T> T fromJson(String json, TypeReference<T> typeRef) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, typeRef);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON 反序列化失败: " + e.getMessage(), e);
        }
    }

    /**
     * 获取 ObjectMapper 实例（用于复杂场景）
     */
    public static ObjectMapper getMapper() {
        return MAPPER;
    }
}
