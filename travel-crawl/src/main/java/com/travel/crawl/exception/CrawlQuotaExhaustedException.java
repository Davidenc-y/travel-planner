package com.travel.crawl.exception;

/** CG-E1⑤：月度配额耗尽（止轮族——服务层捕获即 quotaExhausted 提前停止）。 */
public class CrawlQuotaExhaustedException extends RuntimeException {
    public CrawlQuotaExhaustedException(String message) {
        super(message);
    }
}
