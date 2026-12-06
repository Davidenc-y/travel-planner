package com.travel.domain.guard.sanitizer;

import java.util.function.Consumer;

import com.agentic.framework.core.content.OutputSanitizerPort;

/**
 * CX-F3a：流式输出消毒前置——token sink 包装器（hold-back 窗口滑出）。
 *
 * <p>缺陷背景：DirectAnswerExecutor 先 sink.accept(text) 后 scanOutput——redact 态下
 * 命中词已下发。本包装 hold-back 最长敏感片段长度−1 字符（由
 * {@link VocabFamilyOutputSanitizer#maxPatternLength()} 暴露），窗口内尾部不立即
 * 下发、随下一 chunk 滑出；flush 补发残尾。</p>
 *
 * <p>语义：仅 redact 态产生下发延迟（≤窗口字符数的字符级延迟，非时间延迟）；
 * observe 态 / sanitizer 缺位 / window=0 → 零变化直通。redact 面遮蔽=字面原文
 * （修订③-7 披露随迁：归一形态变体不遮）；含代理收缩（替换 ▇▇▇ 变短）后窗口
 * 边界按消毒后文本滑出=保守安全侧。多字节：advance 内代理回退防拆代理对。</p>
 */
public final class StreamingRedactingSink implements Consumer<String> {

    private final Consumer<String> delegate;
    private final OutputSanitizerPort sanitizer;
    private final boolean redact;
    private final int window;
    private final StringBuilder held = new StringBuilder();

    public StreamingRedactingSink(Consumer<String> delegate, OutputSanitizerPort sanitizer) {
        this(delegate, sanitizer, sanitizer instanceof VocabFamilyOutputSanitizer vos
                && sanitizer.redactAction() ? Math.max(0, vos.maxPatternLength() - 1) : 0);
    }

    /** 显式窗口构造（包私有=单测直驱；window=0 全量直通） */
    StreamingRedactingSink(Consumer<String> delegate, OutputSanitizerPort sanitizer, int window) {
        this.delegate = delegate;
        this.sanitizer = sanitizer;
        this.redact = sanitizer != null && sanitizer.redactAction();
        this.window = this.redact ? Math.max(0, window) : 0;
    }

    @Override
    public void accept(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return;
        }
        if (!redact) {
            delegate.accept(chunk); // observe 态直通（零延迟零变化）
            return;
        }
        // 先消毒合并串再滑窗：跨 emit/held 边界的词面在合并态被完整替换
        //（held 为已消毒残尾——上轮不完整词面保持原文随本轮合并后成词替换；幂等）
        String sanitizedCombined = sanitize(held + chunk);
        String[] out = advance("", sanitizedCombined, window);
        held.setLength(0);
        held.append(out[1]);
        if (!out[0].isEmpty()) {
            delegate.accept(out[0]);
        }
    }

    /** 流末补发残尾（redact 态；observe 态零操作）。 */
    public void flush() {
        if (!redact || held.length() == 0) {
            held.setLength(0);
            return;
        }
        String rest = held.toString();
        held.setLength(0);
        delegate.accept(sanitize(rest));
    }

    private String sanitize(String s) {
        return sanitizer == null ? s : sanitizer.redact(s);
    }

    /**
     * 纯函数核心：held+incoming 合并后按窗口滑出，返回 [可下发前缀, 新 held]。
     * 窗口=0 全量下发；代理对高位的 emit 边界回退防拆多字节字符。
     */
    static String[] advance(String held, String incoming, int window) {
        String combined = held + incoming;
        if (window <= 0) {
            return new String[] {combined, ""}; // 无窗口=全量下发（observe/未知的 sanitizer 面）
        }
        if (combined.length() <= window) {
            return new String[] {"", combined}; // ≤窗口：全持有
        }
        int emitLen = combined.length() - window;
        while (emitLen > 0 && Character.isHighSurrogate(combined.charAt(emitLen - 1))) {
            emitLen -= 1; // 防拆代理对（多字节字符随窗口整体滑出）
        }
        return new String[] {combined.substring(0, emitLen), combined.substring(emitLen)};
    }
}
