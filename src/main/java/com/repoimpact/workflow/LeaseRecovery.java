package com.repoimpact.workflow;

import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.TestExecutionStore;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaRun;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Recovery of runs whose worker is gone, decided by leases instead of by "RUNNING before this process booted".
 *
 * <p>For every RUNNING analysis, RUNNING test impact run and QUEUED or RUNNING execution:
 * <ul>
 *   <li>a <b>valid</b> lease means a worker (in this instance or another) is alive: the run is never touched;</li>
 *   <li>an <b>expired</b> lease means the worker stopped: recovery takes the lease over (an atomic step that fails if the
 *       worker renews at that very moment), marks the run INTERRUPTED, and releases the lease;</li>
 *   <li><b>no lease</b> at all means the run was started by a version older than 7.5b: it is interrupted only when it has
 *       been in that state for at least the orphan grace, because its owner cannot be known.</li>
 * </ul>
 * Because the takeover is exclusive, two instances recovering at once cannot both interrupt a run, and a worker that wakes
 * up afterwards cannot write: its lease is gone and its writes are fenced. The lifecycle rules of 7.5a still apply: only
 * RUNNING (analysis, test impact) or QUEUED/RUNNING (execution) runs can become INTERRUPTED. Nothing is rerun.
 */
public class LeaseRecovery {

    private static final System.Logger LOG = System.getLogger(LeaseRecovery.class.getName());

    public static final String ANALYSIS_MESSAGE =
            "INTERRUPTED: the worker stopped (its lease expired) while this analysis was running; redeliver the webhook to retry";
    public static final String TIA_MESSAGE =
            "INTERRUPTED: the worker stopped (its lease expired) while test impact was being computed; recompute to retry";
    public static final String EXECUTION_MESSAGE =
            "INTERRUPTED: the worker stopped (its lease expired) while this run was queued or running";

    /** Removes what a dead execution may have left behind (containers). Best effort; may be a no-op. */
    @FunctionalInterface
    public interface Cleanup {
        void afterInterrupted(long executionRunId);
    }

    /**
     * @param skippedValid runs left alone because a worker holds a valid lease (or renewed it during recovery)
     * @param skippedYoung runs with no lease that are younger than the orphan grace
     */
    public record Result(List<Long> analyses, List<Long> testImpact, List<Long> executions, int skippedValid,
                         int skippedYoung) {
        public int total() {
            return analyses.size() + testImpact.size() + executions.size();
        }
    }

    private static final int BATCH = 200;

    private final AnalysisStore analyses;
    private final TestImpactStore testImpact;
    private final TestExecutionStore executions;
    private final LeaseStore leases;
    private final LeaseKeeper owner;
    private final Duration orphanGrace;
    private final Clock clock;
    private final Cleanup cleanup;
    private volatile MetricsRegistry metrics;

    public LeaseRecovery(AnalysisStore analyses, TestImpactStore testImpact, TestExecutionStore executions,
                         LeaseStore leases, LeaseKeeper owner, Duration orphanGrace, Clock clock, Cleanup cleanup) {
        this.analyses = analyses;
        this.testImpact = testImpact;
        this.executions = executions;
        this.leases = leases;
        this.owner = owner;
        this.orphanGrace = orphanGrace;
        this.clock = clock;
        this.cleanup = cleanup == null ? id -> { } : cleanup;
    }

    /** Optional: without a registry recovery works the same and counts nothing. */
    public void setMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    private void count(String kind, String result, int n) {
        for (int i = 0; i < n; i++) {
            MetricsRegistry.count(metrics, Metrics.RECOVERY_OPERATIONS, kind, result);
        }
    }

    /** One pass over all three kinds. Never throws: a failure on one run is logged (class only) and the pass goes on. */
    public Result recover() {
        List<Long> a = new ArrayList<>();
        List<Long> t = new ArrayList<>();
        List<Long> e = new ArrayList<>();
        int[] skipped = new int[2];
        try {
            for (RunRecord r : analyses.running(BATCH)) {
                handle(LeaseKeys.analysis(r.id()), r.startedAt(), skipped, () -> analyses.interrupt(r.id(), ANALYSIS_MESSAGE),
                        () -> a.add(r.id()));
            }
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.ERROR, "Recovery of analyses failed: {0}", ex.getClass().getSimpleName());
        }
        try {
            for (TiaRun r : testImpact.running(BATCH)) {
                handle(LeaseKeys.testImpact(r.analysisId()), r.startedAt(), skipped,
                        () -> testImpact.interrupt(r.analysisId(), TIA_MESSAGE), () -> t.add(r.analysisId()));
            }
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.ERROR, "Recovery of test impact runs failed: {0}", ex.getClass().getSimpleName());
        }
        try {
            for (TestExecutionRun r : executions.active(BATCH)) {
                Instant since = r.startedAt() != null ? r.startedAt() : r.queuedAt();
                handle(LeaseKeys.execution(r.id()), since, skipped, () -> executions.interrupt(r.id(), EXECUTION_MESSAGE), () -> {
                    e.add(r.id());
                    try {
                        cleanup.afterInterrupted(r.id());
                    } catch (RuntimeException ex) {
                        LOG.log(System.Logger.Level.WARNING, "Cleanup after an interrupted execution failed: {0}",
                                ex.getClass().getSimpleName());
                    }
                });
            }
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.ERROR, "Recovery of test executions failed: {0}", ex.getClass().getSimpleName());
        }
        count("analysis", "interrupted", a.size());
        count("test_impact", "interrupted", t.size());
        count("execution", "interrupted", e.size());
        count("any", "skipped_live_lease", skipped[0]);
        count("any", "skipped_young", skipped[1]);
        return new Result(List.copyOf(a), List.copyOf(t), List.copyOf(e), skipped[0], skipped[1]);
    }

    @FunctionalInterface
    private interface Interrupt {
        boolean now();
    }

    private void handle(String key, Instant since, int[] skipped, Interrupt interrupt, Runnable recorded) {
        try {
            Optional<LeaseStore.Info> info = leases.find(key);
            if (info.isPresent() && !info.get().expired()) {
                skipped[0]++; // a worker is alive
                return;
            }
            if (info.isEmpty() && (since == null ? Duration.ZERO : Duration.between(since, clock.instant())).compareTo(orphanGrace) < 0) {
                skipped[1]++; // no lease and not old enough to be sure nobody owns it
                return;
            }
            Optional<Lease> mine = leases.acquire(key, owner.newOwner(), owner.ttl());
            if (mine.isEmpty()) {
                skipped[0]++; // renewed or created by a worker between the check and the takeover
                return;
            }
            try {
                if (interrupt.now()) {
                    recorded.run();
                }
            } finally {
                leases.release(mine.get());
            }
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.ERROR, "Could not recover a {0} run: {1}", LeaseKeeper.kindOf(key),
                    ex.getClass().getSimpleName());
        }
    }
}
