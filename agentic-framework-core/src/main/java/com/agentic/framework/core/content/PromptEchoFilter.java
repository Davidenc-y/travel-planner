package com.agentic.framework.core.content;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * CY-A1：提示词回显过滤（中立内核）。模型偶发会把“传给它的指令”复述进输出；
 * 本类用指令文本的若干行首片段作指纹，输出里出现指纹时把指纹到下一个 JSON 起始符之间的内容丢弃。
 * removal-only：只在命中指纹时删内容，绝不改写其余文本。
 */
public final class PromptEchoFilter {

    public static final PromptEchoFilter NOOP = new PromptEchoFilter(List.of());

    private final List<String> fingerprints;

    private PromptEchoFilter(List<String> fingerprints) {
        this.fingerprints = fingerprints;
    }

    /**
     * @param instructionTexts 指令全文（每个子代理一份）
     * @param fingerprintChars 指纹长度（按字符计，不短于 8）
     */
    public static PromptEchoFilter of(Collection<String> instructionTexts, int fingerprintChars) {
        int len = Math.max(8, fingerprintChars);
        Set<String> fps = new LinkedHashSet<>();
        if (instructionTexts != null) {
            for (String instruction : instructionTexts) {
                if (instruction == null || instruction.isBlank()) {
                    continue;
                }
                int taken = 0;
                for (String line : instruction.split("\\R")) {
                    String s = line.strip();
                    if (s.length() < len) {
                        continue;
                    }
                    fps.add(s.substring(0, len));
                    if (++taken >= 3) {
                        break;
                    }
                }
            }
        }
        return new PromptEchoFilter(List.copyOf(fps));
    }

    /** 过滤：命中首个指纹时，保留指纹之前的内容与其后的第一个 JSON 起始处开始的内容。 */
    public String filter(String output) {
        if (output == null || fingerprints.isEmpty()) {
            return output;
        }
        for (String fp : fingerprints) {
            int idx = output.indexOf(fp);
            if (idx < 0) {
                continue;
            }
            String head = output.substring(0, idx).trim();
            String tail = output.substring(idx + fp.length());
            int jsonAt = firstJsonStart(tail);
            String kept = jsonAt >= 0 ? tail.substring(jsonAt) : "";
            String joined = head.isEmpty() ? kept : kept.isEmpty() ? head : head + "\n" + kept;
            return joined.trim().isEmpty() ? "" : joined;
        }
        return output;
    }

    private static int firstJsonStart(String s) {
        int a = s.indexOf('{');
        int b = s.indexOf('[');
        if (a < 0) {
            return b;
        }
        if (b < 0) {
            return a;
        }
        return Math.min(a, b);
    }
}
