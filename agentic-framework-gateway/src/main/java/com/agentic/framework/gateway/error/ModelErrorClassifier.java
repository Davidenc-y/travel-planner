package com.agentic.framework.gateway.error;

/**
 * CK-E9：厂商中立的模型错误三分类。HTTP 状态/响应体提取器由业务注入（框架零 web/webflux 假设）；
 * 403 词形表由业务 yml 注入（committed 载体键 travel.ai.model-error-words.quota / .unavailable，
 * agentic 桥接叙述=消费侧键面并存期记载——框架默认空表）。
 */
public final class ModelErrorClassifier {

    public enum Kind { RATE_LIMITED, QUOTA_EXHAUSTED, UNAVAILABLE, OTHER }

    public record HttpError(int status, String body) { }

    @FunctionalInterface
    public interface HttpErrorExtractor {
        java.util.Optional<HttpError> extract(Throwable t);
    }

    private final HttpErrorExtractor extractor;
    private final java.util.List<String> quotaWords;
    private final java.util.List<String> unavailableWords;

    public ModelErrorClassifier(HttpErrorExtractor extractor,
                                java.util.List<String> quotaWords,
                                java.util.List<String> unavailableWords) {
        this.extractor = java.util.Objects.requireNonNull(extractor, "extractor");
        this.quotaWords = lower(quotaWords);
        this.unavailableWords = lower(unavailableWords);
    }

    public Kind classify(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            java.util.Optional<HttpError> he = extractor.extract(c);
            if (he.isEmpty()) {
                continue;
            }
            int s = he.get().status();
            String b = he.get().body() == null ? "" : he.get().body().toLowerCase();
            if (s == 429) {
                return Kind.RATE_LIMITED;
            }
            if (s == 403 && quotaWords.stream().anyMatch(b::contains)) {
                return Kind.QUOTA_EXHAUSTED;
            }
            if (s == 403 && unavailableWords.stream().anyMatch(b::contains)) {
                return Kind.UNAVAILABLE;
            }
        }
        return Kind.OTHER;
    }

    private static java.util.List<String> lower(java.util.List<String> in) {
        return in == null ? java.util.List.of() : in.stream().map(String::toLowerCase).toList();
    }
}
