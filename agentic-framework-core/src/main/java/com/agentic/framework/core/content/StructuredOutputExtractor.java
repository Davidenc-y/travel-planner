package com.agentic.framework.core.content;

import com.agentic.framework.core.util.JsonOps;

/**
 * CY-A1：模型结构化输出提取（中立内核，零业务语义）。
 * 从一段模型输出里取出首个配平的 JSON 对象或数组，丢掉前后的说明文字与代码围栏；
 * 取不到时返回 {@link Kind#NONE}（调用方保持原文，不改变既有降级语义）。
 */
public final class StructuredOutputExtractor {

    private StructuredOutputExtractor() {
    }

    public enum Kind { OBJECT, ARRAY, NONE }

    /** json=提取到的 JSON 片段；salvaged=true 表示原文里除 JSON 之外还有被丢弃的内容。 */
    public record Result(String json, Kind kind, boolean salvaged) {
        public boolean present() {
            return kind != Kind.NONE && json != null && !json.isEmpty();
        }
    }

    private static final Result NONE = new Result(null, Kind.NONE, false);

    public static Result extract(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String text = stripFence(raw);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '{' && c != '[') {
                continue;
            }
            int end = balancedEnd(text, i);
            if (end < 0) {
                continue;
            }
            String candidate = text.substring(i, end + 1);
            try {
                var node = JsonOps.getMapper().readTree(candidate);
                if (node != null) {
                    Kind kind = node.isObject() ? Kind.OBJECT : node.isArray() ? Kind.ARRAY : Kind.NONE;
                    if (kind != Kind.NONE) {
                        return new Result(candidate, kind, candidate.length() != text.length());
                    }
                }
            } catch (Exception ignored) {
                // 不是合法 JSON：从下一个起始符继续找
            }
        }
        return NONE;
    }

    /** 取首个 JSON 对象；取不到返回 null。 */
    public static String extractJsonObject(String raw) {
        Result r = extract(raw);
        return r.kind() == Kind.OBJECT ? r.json() : null;
    }

    /** 取首个 JSON 数组；取不到返回 null。 */
    public static String extractJsonArray(String raw) {
        Result r = extract(raw);
        return r.kind() == Kind.ARRAY ? r.json() : null;
    }

    /** 从 start（必须是 '{' 或 '['）起做字符串感知的括号配平，返回配平位置的索引；不配平返回 -1。 */
    static int balancedEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (inString) {
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** 去掉整段的 Markdown 代码围栏（```json ... ```）。 */
    static String stripFence(String raw) {
        String t = raw.trim();
        if (t.startsWith("```")) {
            int firstNl = t.indexOf('\n');
            int lastIdx = t.lastIndexOf("```");
            if (firstNl > 0 && lastIdx > firstNl) {
                t = t.substring(firstNl + 1, lastIdx).trim();
            }
        }
        return t;
    }
}
