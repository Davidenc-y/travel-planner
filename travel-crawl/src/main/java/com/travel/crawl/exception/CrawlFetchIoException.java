package com.travel.crawl.exception;

/** CG-E1⑤：抓取 IO 面非受检包裹（组合器 recordFailure 通道；独立于止轮族——
 *  网络面语义=退避/换源，不再与配额耗尽同型混义）。 */
public class CrawlFetchIoException extends RuntimeException {
    public CrawlFetchIoException(String message, Throwable cause) {
        super(message, cause);
    }
}
