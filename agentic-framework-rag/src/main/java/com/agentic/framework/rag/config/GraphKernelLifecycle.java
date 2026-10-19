package com.agentic.framework.rag.config;

import com.agentic.framework.async.core.AgenticExecutors;
import com.agentic.framework.rag.graph.GraphKernel;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.support.CronExpression;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * BV-8：host-neutral graph lifecycle. First load happens on start; subsequent
 * refreshes use the configured cron without host @Scheduled scanning.
 */
public final class GraphKernelLifecycle implements SmartLifecycle {

    private final GraphKernel graphKernel;
    private final CronExpression refreshCron;
    private final ZoneId zoneId;
    private volatile boolean running;
    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> nextRefresh;

    public GraphKernelLifecycle(GraphKernel graphKernel, String refreshCron) {
        this(graphKernel, CronExpression.parse(refreshCron), ZoneId.systemDefault());
    }

    GraphKernelLifecycle(GraphKernel graphKernel, CronExpression refreshCron, ZoneId zoneId) {
        this.graphKernel = graphKernel;
        this.refreshCron = refreshCron;
        this.zoneId = zoneId;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        graphKernel.loadOnStartup();
        scheduler = AgenticExecutors.createScheduled("agentic-rag-graph-refresh", 1);
        scheduleNext();
    }

    private void scheduleNext() {
        if (!running) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(zoneId);
        LocalDateTime next = refreshCron.next(now);
        if (next == null) {
            return;
        }
        long delayMs = Math.max(0L, Duration.between(now, next).toMillis());
        nextRefresh = scheduler.schedule(() -> {
            try {
                graphKernel.refreshDaily();
            } finally {
                scheduleNext();
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (nextRefresh != null) {
            nextRefresh.cancel(false);
            nextRefresh = null;
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }
}
