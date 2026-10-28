package com.travel.crawl.exception;

/** CG-E1⑤：高德致命响应（CF-B4 info-string 分类——key/配额族止轮，网络面保持退避）。 */
public class AmapFatalResponseException extends RuntimeException {
    public AmapFatalResponseException(String message) {
        super(message);
    }
}
