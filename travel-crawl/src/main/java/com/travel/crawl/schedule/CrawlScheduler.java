package com.travel.crawl.schedule;

import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.service.CrawlService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 爬虫定时任务（F104 2.5）：每小时一轮，可配 cron；防重入由 CrawlService 的 running 保证。
 * 每轮 2 城市 × 最多 5 请求，实配 8 城约 4 小时覆盖一轮全量（CF-B4 注释真值修正：
 * 旧"337 城/169 小时"失真——cities 实配 8 城，附件 A §3 实锚）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CrawlScheduler {

    private final CrawlService crawlService;
    private final CrawlProperties props;

    @Scheduled(cron = "${travel.crawl.schedule-cron:0 0 * * * ?}")
    public void scheduledRound() {
        if (!props.isEnabled()) {
            log.info("[Crawl] 定时任务跳过：travel.crawl.enabled=false");
            return;
        }
        try {
            Map<String, Object> result = crawlService.runRound(null);
            log.info("[Crawl] 定时轮完成: {}", result);
            if ("busy".equals(result.get("state"))) {
                log.warn("[Crawl] 定时轮跳过：上一轮仍在运行（round 过长会推迟导入，F122 已改每页发布）");
            }
        } catch (Exception e) {
            log.warn("[Crawl] 定时轮执行异常（下一轮自动重试）: {}", e.getMessage());
        }
    }
}
