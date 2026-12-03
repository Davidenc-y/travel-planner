package com.travel.common.enums;

/** CW-D3：任务级失败原因（稳定机器码 + 面向用户的中文说明）；技术细节留在 EtlTask.error。 */
public enum TaskErrorCode {
    ETL_TARGET_MISSING("景点已不存在，任务已跳过", true),
    ETL_STORE_UNAVAILABLE("搜索引擎或向量库暂不可用，请稍后重试", true),
    ETL_EMBED_TIMEOUT("向量化超时，请稍后重试", true),
    ETL_RETRIES_EXCEEDED("多次重试仍失败，已停止，请人工处理", false),
    ETL_UNKNOWN("索引重建失败", false);

    private final String userMessage;
    private final boolean retryable;

    TaskErrorCode(String userMessage, boolean retryable) {
        this.userMessage = userMessage;
        this.retryable = retryable;
    }

    public String code() {
        return name();
    }

    public String getUserMessage() {
        return userMessage;
    }

    public boolean isRetryable() {
        return retryable;
    }

    /** 由技术细节归类（关键字匹配；缺省 ETL_UNKNOWN）。 */
    public static TaskErrorCode classify(String detail) {
        if (detail == null) {
            return ETL_UNKNOWN;
        }
        String d = detail.toLowerCase();
        if (d.contains("not found") || d.contains("不存在") || d.contains("missing")) {
            return ETL_TARGET_MISSING;
        }
        if (d.contains("timeout") || d.contains("timed out")) {
            return ETL_EMBED_TIMEOUT;
        }
        if (d.contains("connection") || d.contains("refused") || d.contains("unavailable")
                || d.contains("elasticsearch") || d.contains("milvus")) {
            return ETL_STORE_UNAVAILABLE;
        }
        if (d.contains("retry") || d.contains("retries") || d.contains("dead")) {
            return ETL_RETRIES_EXCEEDED;
        }
        return ETL_UNKNOWN;
    }
}
