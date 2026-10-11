package com.agentic.framework.workflow.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * æ¡æ¶æ¬å° JSON æä½ï¼BK-6b-1ï¼æ¿ä»£ com.travel.common.util.JsonUtilsâ—E-92 fw import com.travel=0ï¼ã
 *
 * <p>MAPPER éç½®ä¸ JsonUtils éé¡¹åæï¼JavaTimeModule/WRITE_DATES_AS_TIMESTAMPS ç¦ç¨/FAIL_ON_UNKNOWN_PROPERTIES å³é­ï¼ï¼æ¹æ³åååè¯­ä¹ï¼toJson/fromJson/getMapperï¼â—è°ç¨ç¹é¶æ¹å¨ã
 * æ¨¡åèªæ²»åä½ï¼workflow/rag åä¸ä»½ï¼æ ä¾èµå³ç³»ï¼ï¼åå¹¶è¯å®¡çå®¡è®¡çªã</p>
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

    /** å¯¹è±¡è½¬ JSON ï¼null å®¹éï¼åºååå¤±è´¥æ RuntimeExceptionï¼ä¸ JsonUtils åè¯­ä¹ï¼ */
    public static String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON åºååå¤±è´¥: " + e.getMessage(), e);
        }
    }

    /** JSON è½¬å¯¹è±¡ï¼null/ç©ºå®¹éï¼ååºååå¤±è´¥æ RuntimeExceptionï¼ */
    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("JSON ååºååå¤±è´¥: " + e.getMessage(), e);
        }
    }

    /** JSON è¯»æ ï¼ç´é mapperï¼å¼å¸¸ç±è°ç¨æ¹å¤çâ—ä¸å getMapper().readTree å½¢æä¸è´ï¼ */
    public static JsonNode readTree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new RuntimeException("JSON readTree å¤±è´¥: " + e.getMessage(), e);
        }
    }
}
