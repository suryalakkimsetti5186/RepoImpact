package com.repoimpact.workflow;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Looks for due retries on a fixed delay, so retries that were scheduled before a restart are started once the
 * application is up again. An interval of zero means "start-up pass only".
 */
public final class RetrySweeper implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(RetrySweeper.class.getName());

    private final RetryDispatcher dispatcher;
    private final Duration interval;
    private ScheduledExecutorService scheduler;

    public RetrySweeper(RetryDispatcher dispatcher, Duration interval) {
        this.dispatcher = dispatcher;
        this.interval = interval;
    }

    public synchronized void start() {
        if (scheduler != null || interval.isZero() || interval.isNegative()) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "retry-sweeper");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::sweep, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** One pass; never throws, so a failing pass cannot stop the schedule. */
    public RetryDispatcher.Result sweep() {
        try {
            RetryDispatcher.Result r = dispatcher.dispatchDue();
            if (r.total() > 0) {
                LOG.log(System.Logger.Level.INFO, "Retries: {0} started, {1} cancelled, {2} postponed, {3} succeeded, {4} in progress",
                        r.dispatched(), r.cancelled(), r.rescheduled(), r.succeeded(), r.inProgress());
            }
            return r;
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Retry pass failed: {0}", e.getClass().getSimpleName());
            return new RetryDispatcher.Result(0, 0, 0, 0, 0);
        }
    }

    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }
}
