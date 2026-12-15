package com.travel.crawl.schedule;

import com.travel.crawl.config.CrawlProperties;
import com.travel.crawl.pipeline.CrawlImportChainProbe;
import com.travel.crawl.service.CrawlService;
import com.agentic.framework.lock.annotation.AgenticLock;
import com.agentic.framework.lock.annotation.LockStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 爬虫定时任务（F104 2.5）：每小时一轮，可配 cron；防重入由 CrawlService 的 running 保证。
 * 每轮抓取城市数由 travel.crawl.batch-cities-per-round 决定（缺省 2）；城市面=城市目录
 * （CX-E2 开关开启时）∪ cities-extra，覆盖一轮全量所需时间随城市数变化，不在此写死。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CrawlScheduler {

    private final CrawlService crawlService;
    private final CrawlProperties props;
    /** CY-D1 op5：导入链守卫（探针 @ConditionalOnProperty 装配；缺位=探针关闭，视为就绪不阻断）。
     *  审计修复（CY-AUDIT-12）：只有知识服务明确答复“目录不在导入白名单下”才拦；探针没问出结果
     *  （知识服务不可达/令牌不符/超时）不拦——抓取不依赖对方在线。 */
    @Autowired(required = false)
    private CrawlImportChainProbe importChainProbe;

    @Scheduled(cron = "${travel.crawl.schedule-cron:0 0 * * * ?}")
    // CX-F1 op3：多实例调度锁（同仓判例 EtlChangeScanService——SKIP_AFTER_RETRY+waitSeconds=0
    // =抢不到即跳过本轮；进程内 running 旗标保留作二道防线）
    @AgenticLock(name = "'crawl:round:scheduled'", strategy = LockStrategy.SKIP_AFTER_RETRY, waitSeconds = 0)
    public void scheduledRound() {
        if (!props.isEnabled()) {
            log.info("[Crawl] 定时任务跳过：travel.crawl.enabled=false");
            return;
        }
        // CY-D1 op5：导入链不通（文件目录不在 knowledge 导入白名单之下）→ 跳过本轮定时抓取
        if (importChainProbe != null && !importChainProbe.isChainReady()) {
            log.error("[Crawl] 导入链不通（{}），跳过本轮定时抓取", importChainProbe.currentDetail());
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
