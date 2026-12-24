package com.repoimpact.workflow;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs {@link LeaseRecovery} on a fixed delay, so a worker that dies while the other instances keep running is found
 * once its lease expires, not only at the next start-up. An interval of zero means "start-up pass only".
 */
public final class LeaseSweeper implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(LeaseSweeper.class.getName());

    private final LeaseRecovery recovery;
    private final Duration interval;
    private ScheduledExecutorService scheduler;
    private volatile Runnable afterSweep = () -> { };

    public LeaseSweeper(LeaseRecovery recovery, Duration interval) {
        this.recovery = recovery;
        this.interval = interval;
    }

    /** Extra work for every pass (for example handing stalled PENDING runs to the workers again). Must not throw. */
    public void setAfterSweep(Runnable afterSweep) {
        this.afterSweep = afterSweep == null ? () -> { } : afterSweep;
    }

    public synchronized void start() {
        if (scheduler != null || interval.isZero() || interval.isNegative()) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "lease-recovery");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::sweep, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** One pass; never throws, so a failing pass cannot stop the schedule. */
    void sweep() {
        try {
            LeaseRecovery.Result r = recovery.recover();
            if (r.total() > 0) {
                LOG.log(System.Logger.Level.INFO, "Lease recovery interrupted {0} analyses, {1} test impact runs and {2} executions",
                        r.analyses().size(), r.testImpact().size(), r.executions().size());
            }
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Lease recovery pass failed: {0}", e.getClass().getSimpleName());
        }
        try {
            afterSweep.run();
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Pass after lease recovery failed: {0}", e.getClass().getSimpleName());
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
