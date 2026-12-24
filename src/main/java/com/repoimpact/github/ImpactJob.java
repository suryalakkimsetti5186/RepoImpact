package com.repoimpact.github;

<<<<<<< HEAD
import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.impact.CommitImpactService;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.IllegalTransitionException;
<<<<<<< HEAD
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.RetryCoordinator;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768


/**
 * Runs one analysis: gets the commits, finds the changed methods, finds the methods they affect, and
 * stores the result. Any failure is recorded on the run instead of being thrown, so a bad repository
 * or a missing commit shows up as a FAILED run rather than a lost event.
 */
public class ImpactJob {

    /** How the two commits are turned into a report; replaceable so tests can count or fail it. */
    public interface Analysis {
        CommitImpact analyze(java.nio.file.Path repo, String oldRev, String newRev) throws java.io.IOException;
    }

    private final RepositoryManager repositories;
    private final AnalysisStore store;
    private final Analysis analysis;
    private AfterAnalysis afterAnalysis;
<<<<<<< HEAD
    private LeaseKeeper leases;
    private RetryCoordinator retries;
    private volatile MetricsRegistry metrics;
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768

    /** Work that follows a completed run, such as the Phase 5 test impact analysis. */
    public interface AfterAnalysis {
        void run(long runId, RepositoryManager.Prepared prepared);
    }

    public void setAfterAnalysis(AfterAnalysis afterAnalysis) {
        this.afterAnalysis = afterAnalysis;
    }

<<<<<<< HEAD
    /**
     * Turns on failure classification and bounded retries for analyses. A failed run is still marked FAILED exactly as
     * before; the retry record only says whether, and when, it will be requeued. Without one nothing changes.
     */
    public void setRetries(RetryCoordinator retries) {
        this.retries = retries;
    }

    /**
     * Turns on database leases. With a keeper, a run is only started by the worker that holds its lease, the lease is
     * renewed while the run works, and every write of the run is refused once the lease is lost (for example because
     * another instance recovered the run). Without one the job behaves as before.
     */
    public void setMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    private void finished(String status, long startedNanos) {
        MetricsRegistry m = metrics;
        MetricsRegistry.count(m, Metrics.JOBS_FINISHED, "analysis", status);
        MetricsRegistry.time(m, Metrics.JOB_DURATION, (System.nanoTime() - startedNanos) / 1e9, "analysis", status);
    }

    public void setLeases(LeaseKeeper leases) {
        this.leases = leases;
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    public ImpactJob(RepositoryManager repositories, AnalysisStore store) {
        this(repositories, store, new CommitImpactService()::analyze);
    }

    public ImpactJob(RepositoryManager repositories, AnalysisStore store, Analysis analysis) {
        this.repositories = repositories;
        this.store = store;
        this.analysis = analysis;
    }

    public void run(long runId, WebhookEvent event) {
<<<<<<< HEAD
        long startedNanos = System.nanoTime();
        LeaseKeeper.Held held = null;
        try {
            if (leases != null) {
                java.util.Optional<LeaseKeeper.Held> acquired;
                try {
                    acquired = leases.acquire(LeaseKeys.analysis(runId));
                } catch (RuntimeException e) {
                    // The database could not be asked. The run stays PENDING (the pending-run dispatcher tries it again);
                    // marking it FAILED here could contradict a worker that did get the lease.
                    System.err.println("Run " + runId + " could not be claimed (" + e.getClass().getSimpleName() + "); left pending");
                    return;
                }
                if (acquired.isEmpty()) {
                    // another worker holds a live lease on this run; it is that worker's to finish or recovery's to settle
                    System.err.println("Run " + runId + " is being handled by another worker; skipped here");
                    return;
                }
                held = acquired.get();
            }
            var lease = held == null ? null : held.lease();
            if (lease == null) {
                store.markRunning(runId);
            } else {
                store.markRunning(runId, lease);
            }
            RepositoryManager.Prepared prepared = repositories.prepare(event);
            store.recordCompareBase(runId, prepared.compareBaseSha());
            CommitImpact impact = analysis.analyze(prepared.repo(), prepared.compareBaseSha(), prepared.headSha());
            if (held != null) {
                held.assertHeld();
            }
            if (lease == null) {
                store.complete(runId, impact);
            } else {
                store.complete(runId, impact, lease);
            }
            finished("completed", startedNanos);
            if (retries != null) {
                retries.succeeded(RetryKind.ANALYSIS, runId);
            }
            if (held != null) {
                // the analysis is over; the follow-up work takes its own leases
                held.close();
                held = null;
            }
=======
        try {
            store.markRunning(runId);
            RepositoryManager.Prepared prepared = repositories.prepare(event);
            store.recordCompareBase(runId, prepared.compareBaseSha());
            CommitImpact impact = analysis.analyze(prepared.repo(), prepared.compareBaseSha(), prepared.headSha());
            store.complete(runId, impact);
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            if (afterAnalysis != null) {
                try {
                    afterAnalysis.run(runId, prepared);
                } catch (RuntimeException followUp) {
                    // the Phase 4 report is already stored; a failing follow-up must not undo it
                    System.err.println("Follow-up of run " + runId + " failed: " + followUp.getMessage());
                }
            }
<<<<<<< HEAD
        } catch (LeaseLostException e) {
            // Another instance recovered or claimed the run. It owns the outcome now, so this worker writes nothing.
            System.err.println("Run " + runId + " lost its lease; this worker's result is discarded");
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        } catch (IllegalTransitionException e) {
            // Someone else changed the run first (an operator cancelled it, or recovery marked it interrupted). The
            // stored status is the truth, so nothing is overwritten and nothing is reported as failed.
            System.err.println("Run " + runId + " was not changed: " + e.getMessage());
        } catch (Exception | StackOverflowError e) {
            // Never let an event disappear silently; the run keeps the reason.
            try {
<<<<<<< HEAD
                if (held != null && held.lost()) {
                    System.err.println("Run " + runId + " lost its lease; this worker's failure is not recorded");
                } else {
                    RetryDecision decision = retries == null ? null : retries.plan(RetryKind.ANALYSIS, runId, e);
                    String message = describe(e) + (decision == null ? "" : " [" + decision.summary() + "]");
                    var lease = held == null ? null : held.lease();
                    if (lease == null) {
                        store.fail(runId, message);
                    } else {
                        store.fail(runId, message, lease);
                    }
                    finished("failed", startedNanos);
                    if (decision != null) {
                        retries.commit(RetryKind.ANALYSIS, runId, decision, lease);
                    }
                }
            } catch (LeaseLostException lost) {
                System.err.println("Run " + runId + " lost its lease; this worker's failure is not recorded");
            } catch (RuntimeException storeFailure) {
                System.err.println("Could not record failure of run " + runId + ": " + storeFailure.getMessage());
            }
        } finally {
            if (held != null) {
                held.close();
            }
=======
                store.fail(runId, describe(e));
            } catch (RuntimeException storeFailure) {
                System.err.println("Could not record failure of run " + runId + ": " + storeFailure.getMessage());
            }
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        }
    }

    private static String describe(Throwable e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
