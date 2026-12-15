package com.travel.crawl.exception;

/** CY-D2 op2：页抓取失败（网络/重试耗尽/熔断/中断）——不是空页：调用方不得把它当"该城自然完成"而推进游标。 */
public class CrawlPageFetchFailedException extends RuntimeException {
    public CrawlPageFetchFailedException(String message) {
        super(message);
    }
}
