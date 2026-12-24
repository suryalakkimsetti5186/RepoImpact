package com.repoimpact.workflow;

import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RetryStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.tia.TestImpactRunner;

import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongFunction;
import java.util.function.Predicate;

/**
 * Starts the retries that are due. It runs on every instance; the database decides which one gets each retry
 * ({@link RetryStore#claimDue} is atomic), and the work itself is then protected by the normal leases and transition
 * rules, so a retry never bypasses the lifecycle: a FAILED analysis goes back to PENDING through the same requeue
 * a redelivery uses, and is then started by {@code ImpactJob} like any other run, under its own lease.
 *
 * <p>Nothing here sleeps or holds a transaction: a retry is due when its stored time has passed.
 */
public final class RetryDispatcher {

    private static final System.Logger LOG = System.getLogger(RetryDispatcher.class.getName());
    private static final int BATCH = 50;

    /** Hands an analysis to the analysis workers; throws {@link RejectedExecutionException} when they are full. */
    public interface AnalysisStarter {
        void start(RunRecord run);
    }

    /** Counts of what one pass did, for logs and tests. */
    public record Result(int dispatched, int cancelled, int rescheduled, int succeeded, int inProgress) {
        public int total() {
            return dispatched + cancelled + rescheduled + succeeded + inProgress;
        }
    }

    private final RetryStore retries;
    private final AnalysisStore analyses;
    private final AnalysisStarter analysisStarter;
    private final LongFunction<TestImpactRunner.Start> recompute;
    private final LongFunction<CommentScheduler.Scheduled> comments;
    private final Predicate<RunRecord> superseded;
    private final RetrySettings settings;
    private volatile com.repoimpact.metrics.MetricsRegistry metrics;

    /** Phase 7.5d: optional metrics; null (the default) records nothing. */
    public void setMetrics(com.repoimpact.metrics.MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    public RetryDispatcher(RetryStore retries, AnalysisStore analyses, AnalysisStarter analysisStarter,
                           LongFunction<TestImpactRunner.Start> recompute, LongFunction<CommentScheduler.Scheduled> comments,
                           Predicate<RunRecord> superseded, RetrySettings settings) {
        this.retries = retries;
        this.analyses = analyses;
        this.analysisStarter = analysisStarter;
        this.recompute = recompute;
        this.comments = comments;
        this.superseded = superseded == null ? run -> false : superseded;
        this.settings = settings;
    }

    /** One pass. Never throws. */
    public Result dispatchDue() {
        int[] n = new int[5]; // dispatched, cancelled, rescheduled, succeeded, inProgress
        List<RetryRecord> due;
        try {
            due = retries.claimDue(BATCH, settings.staleDispatch().toSeconds());
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not look for due retries: {0}", e.getClass().getSimpleName());
            return new Result(0, 0, 0, 0, 0);
        }
        for (RetryRecord record : due) {
            try {
                int before = n[0];
                handle(record, n);
                if (n[0] > before) {
                    com.repoimpact.metrics.MetricsRegistry.count(metrics, com.repoimpact.metrics.Metrics.RETRIES_DISPATCHED,
                            record.kind().name().toLowerCase(java.util.Locale.ROOT));
                }
            } catch (RuntimeException e) {
                // a retry that cannot even be started must not loop forever: it ends here
                LOG.log(System.Logger.Level.WARNING, "Retry of {0} {1} could not be started: {2}", record.kind(), record.runId(),
                        e.getClass().getSimpleName());
                retries.cancel(record.kind(), record.runId(), "DISPATCH_ERROR");
                n[1]++;
            }
        }
        return new Result(n[0], n[1], n[2], n[3], n[4]);
    }

    private void handle(RetryRecord r, int[] n) {
        switch (r.kind()) {
            case ANALYSIS -> analysis(r, n, true);
            case TEST_IMPACT -> testImpact(r, n);
            case COMMENT -> comment(r, n);
            case EXECUTION -> cancel(r, "EXECUTIONS_NEVER_RETRIED", n); // never scheduled; defensive
        }
    }

    private void cancel(RetryRecord r, String code, int[] n) {
        retries.cancel(r.kind(), r.runId(), code);
        n[1]++;
    }

    private void analysis(RetryRecord r, int[] n, boolean mayRequeue) {
        RunRecord run = analyses.find(r.runId()).orElse(null);
        if (run == null) {
            cancel(r, "RUN_MISSING", n);
            return;
        }
        switch (run.status()) {
            case FAILED -> {
                if (superseded.test(run)) {
                    cancel(r, "SUPERSEDED", n);
                } else if (!stillClaimed(r)) {
                    n[1]++; // an operator cancelled the retry after it was claimed: the run stays FAILED
                } else if (analyses.requeue(run.id())) {
                    startUnlessCancelled(r, run, n);
                } else if (mayRequeue) {
                    analysis(r, n, false); // somebody else changed it between the read and the requeue: look once more
                } else {
                    cancel(r, "REQUEUE_REFUSED", n);
                }
            }
            case PENDING -> {
                if (superseded.test(run)) {
                    cancel(r, "SUPERSEDED", n);
                } else {
                    startUnlessCancelled(r, run, n);
                }
            }
            case RUNNING -> {
                retries.touch(r.kind(), r.runId());
                n[4]++;
            }
            case COMPLETED -> {
                retries.markSucceeded(r.kind(), r.runId());
                n[3]++;
            }
            case CANCELLED -> cancel(r, "WORKFLOW_CANCELLED", n);
            case INTERRUPTED -> cancel(r, "RUN_INTERRUPTED", n);
        }
    }

    /** True while the retry row is still the claim this dispatcher took (an operator may have cancelled it since). */
    private boolean stillClaimed(RetryRecord r) {
        return retries.find(r.kind(), r.runId()).map(x -> x.state() == RetryState.DISPATCHED).orElse(false);
    }

    /**
     * Starts the run unless the retry was cancelled in the meantime. The run is already PENDING here, so a cancelled retry
     * also cancels the run (PENDING to CANCELLED, row locked): otherwise a restart would pick the orphan up again.
     */
    private void startUnlessCancelled(RetryRecord r, RunRecord run, int[] n) {
        if (!stillClaimed(r)) {
            analyses.cancel(run.id(), "the retry was cancelled before the run started");
            n[1]++;
            return;
        }
        start(r, run, n);
    }

    private void start(RetryRecord r, RunRecord run, int[] n) {
        try {
            analysisStarter.start(run);
            n[0]++;
        } catch (RejectedExecutionException e) {
            // nothing ran, so no attempt is used up; the run stays PENDING and is tried again shortly
            retries.reschedule(r.kind(), r.runId(), settings.initialDelay().toSeconds());
            n[2]++;
        }
    }

    private void testImpact(RetryRecord r, int[] n) {
        TestImpactRunner.Start s = recompute.apply(r.runId());
        switch (s) {
            case STARTED, ALREADY_RUNNING -> {
                retries.touch(r.kind(), r.runId());
                n[0] += s == TestImpactRunner.Start.STARTED ? 1 : 0;
                n[4] += s == TestImpactRunner.Start.STARTED ? 0 : 1;
            }
            case BUSY -> {
                retries.reschedule(r.kind(), r.runId(), settings.initialDelay().toSeconds());
                n[2]++;
            }
            case NOT_FOUND -> cancel(r, "RUN_MISSING", n);
            case NOT_READY -> cancel(r, "RUN_NOT_COMPLETED", n);
        }
    }

    private void comment(RetryRecord r, int[] n) {
        CommentScheduler.Scheduled s = comments.apply(r.runId());
        switch (s) {
            case QUEUED -> {
                retries.touch(r.kind(), r.runId());
                n[0]++;
            }
            case COALESCED -> {
                retries.touch(r.kind(), r.runId());
                n[4]++;
            }
            case REJECTED -> {
                retries.reschedule(r.kind(), r.runId(), settings.initialDelay().toSeconds());
                n[2]++;
            }
            case DISABLED -> cancel(r, "COMMENTS_DISABLED", n);
        }
    }
}
