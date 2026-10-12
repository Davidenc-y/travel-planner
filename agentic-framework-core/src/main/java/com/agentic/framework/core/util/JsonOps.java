package com.agentic.framework.core.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * 框架本地 JSON 操作（BK-6b-1：替代 com.travel.common.util.JsonUtils——E-92 fw import com.travel=0）。
 *
 * <p>MAPPER 配置与 JsonUtils 逐项同构（JavaTimeModule/WRITE_DATES_AS_TIMESTAMPS 禁用/FAIL_ON_UNKNOWN_PROPERTIES 关闭），方法同名同语义（toJson/fromJson/getMapper）——调用点零改动。
 * 模块自治冗余（workflow/rag 各一份，无依赖关系）：合并评审留审计窗。</p>
 */
public final class JsonOps {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private JsonOps() {
    }

    public static ObjectMapper getMapper() {
        return MAPPER;
    }

    /** 对象转 JSON （null 容错；序列化失败抛 RuntimeException，与 JsonUtils 同语义） */
    public static String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON 序列化失败: " + e.getMessage(), e);
        }
    }

    /** JSON 转对象（null/空容错；反序列化失败抛 RuntimeException） */
    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON 反序列化失败: " + e.getMessage(), e);
        }
    }

    /** JSON 读树（直通 mapper，异常由调用方处理——与原 getMapper().readTree 形态一致） */
    public static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new RuntimeException("JSON readTree 失败: " + e.getMessage(), e);
        }
    }
}
