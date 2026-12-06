package com.travel.crawl.config;

import com.travel.crawl.source.CrawlSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/** CX-F1 op1：启动期数据源自检——无 key/全源禁用时 WARN 一次（与 doRound 无源短路同一判定）。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CrawlStartupProbe implements ApplicationRunner {

    private final List<CrawlSource> sources;
    private final CrawlProperties props;

    @Override
    public void run(ApplicationArguments args) {
        if (props.isRoundRequiresSource() && sources.stream().noneMatch(CrawlSource::enabled)) {
            log.warn("[Crawl] 启动自检：无可用数据源（key 缺失或全源禁用），"
                    + "定时轮将跳过且不推进游标（travel.crawl.round-requires-source=false 可回退旧行为）");
        }
    }
}
