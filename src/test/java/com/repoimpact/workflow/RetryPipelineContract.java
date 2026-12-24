package com.repoimpact.workflow;

import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.ImpactJob;
import com.repoimpact.github.PendingRunDispatcher;
import com.repoimpact.github.RepositoryManager;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RetryStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5c end to end on the analysis path: ImpactJob fails, the retry is stored, the dispatcher requeues and restarts
 * the run through the normal lifecycle. Run against the in-memory stores and the JDBC stores (H2).
 */
final class RetryPipelineContract {

    record Env(AnalysisStore analyses, LeaseStore leases, Supplier<RetryStore> retries, Runnable backoffPassed,
               Runnable claimGoesStale, Consumer<String> expireLease) {
    }

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final CommitImpact EMPTY = new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());

    private RetryPipelineContract() {
    }

    /** One "application instance": its own job, coordinator and dispatcher over the shared stores. */
    static final class Node {
        final RetryStore retries;
        final RetryCoordinator coordinator;
        final ImpactJob job;
        final RetryDispatcher dispatcher;
        final List<Long> started = new ArrayList<>();
        final List<String> failures = new ArrayList<>();
        int analysed;

        Node(Env e, String name, RetrySettings settings, Supplier<Throwable> failure) {
            this.retries = e.retries().get();
            this.coordinator = new RetryCoordinator(retries, new RetryPolicy(settings, () -> 0), new FailureClassifier());
            RepositoryManager repos = new RepositoryManager(Path.of("unused"), "https://github.com", "") {
                @Override
                public Prepared prepare(WebhookEvent ev) {
                    return new Prepared(Path.of("unused"), A, A, B);
                }
            };
            this.job = new ImpactJob(repos, e.analyses(), (repo, o, n) -> {
                analysed++;
                Throwable t = failure.get();
                if (t instanceof IOException io) {
                    throw io;
                }
                if (t instanceof RuntimeException re) {
                    throw re;
                }
                return EMPTY;
            });
            this.job.setLeases(new LeaseKeeper(e.leases(), name, Duration.ofSeconds(120), Duration.ofSeconds(30)));
            this.job.setRetries(coordinator);
            this.dispatcher = new RetryDispatcher(retries, e.analyses(), run -> {
                started.add(run.id());
                job.run(run.id(), PendingRunDispatcher.eventOf(run));
            }, id -> null, id -> null, run -> false, settings);
        }
    }

    static RetrySettings settings(String enabled, String attempts, String unknown) {
        return RetrySettings.parse(enabled, attempts, "30", "600", "2.0", "0", unknown, "15", "300");
    }

    private static long accept(Env e, String delivery) {
        return e.analyses().accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", A, B, 3,
                "opened", delivery))).runId();
    }

    private static WebhookEvent event(Env e, long id) {
        return PendingRunDispatcher.eventOf(e.analyses().find(id).orElseThrow());
    }

    private static RetryRecord row(Node n, long id) {
        return n.retries.find(RetryKind.ANALYSIS, id).orElseThrow();
    }

    private static IOException timeout() {
        return new SocketTimeoutException("internal-host-9.example read timed out");
    }

    // -------------------------------------------------------------------------------------------------------

    static void aTransientFailureIsRecordedAsFailedWithASchedulingSummary(Env e) {
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));

        RunRecord run = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.FAILED, run.status(), "the lifecycle is unchanged: the run FAILED");
        assertTrue(run.error().contains("[TRANSIENT, attempt 1 of 3, retry in 30s]"), run.error());
        RetryRecord r = row(n, id);
        assertEquals(RetryState.SCHEDULED, r.state());
        assertEquals(1, r.attempt());
        assertEquals(3, r.maxAttempts());
        assertFalse(r.reason().contains("internal-host-9"), "the stored retry reason never contains exception text: " + r.reason());
    }

    static void aPermanentFailureIsNeverScheduled(Env e) {
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> new IllegalArgumentException("bad revision"));
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        assertEquals(RetryState.NOT_RETRYABLE, row(n, id).state());
        assertTrue(e.analyses().find(id).orElseThrow().error().contains("not retried"));
        e.backoffPassed().run();
        assertEquals(0, n.dispatcher.dispatchDue().total(), "nothing is due");
        assertEquals(1, n.analysed);
    }

    static void aTransientFailureIsRetriedThroughTheLifecycleAndSucceeds(Env e) {
        int[] calls = {0};
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> ++calls[0] < 3 ? timeout() : null);
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        assertEquals(RunStatus.FAILED, e.analyses().find(id).orElseThrow().status());

        assertEquals(0, n.dispatcher.dispatchDue().total(), "no retry before its backoff has passed");
        e.backoffPassed().run();
        assertEquals(1, n.dispatcher.dispatchDue().dispatched());
        assertEquals(RunStatus.FAILED, e.analyses().find(id).orElseThrow().status(), "the second attempt failed too");
        RetryRecord second = row(n, id);
        assertEquals(RetryState.SCHEDULED, second.state());
        assertEquals(2, second.attempt(), "the attempt count continued from the first");
        assertTrue(e.analyses().find(id).orElseThrow().error().contains("attempt 2 of 3"));

        e.backoffPassed().run();
        assertEquals(1, n.dispatcher.dispatchDue().dispatched());
        assertEquals(RunStatus.COMPLETED, e.analyses().find(id).orElseThrow().status());
        assertEquals(RetryState.SUCCEEDED, row(n, id).state());
        assertEquals(3, n.analysed);
        e.backoffPassed().run();
        assertEquals(0, n.dispatcher.dispatchDue().total(), "a finished retry is never started again");
    }

    static void retriesStopAtTheMaximumAndTheFailureIsFinal(Env e) {
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        for (int i = 0; i < 2; i++) {
            e.backoffPassed().run();
            assertEquals(1, n.dispatcher.dispatchDue().dispatched());
        }
        RetryRecord last = row(n, id);
        assertEquals(RetryState.EXHAUSTED, last.state());
        assertEquals(3, last.attempt());
        assertEquals(3, n.analysed, "exactly the allowed number of attempts ran");
        assertEquals(RunStatus.FAILED, e.analyses().find(id).orElseThrow().status(), "the final status is FAILED");
        assertTrue(e.analyses().find(id).orElseThrow().error().contains("attempts exhausted (3 of 3)"));
        for (int i = 0; i < 3; i++) {
            e.backoffPassed().run();
            e.claimGoesStale().run();
            assertEquals(0, n.dispatcher.dispatchDue().total());
        }
        assertEquals(3, n.analysed, "no further attempt, ever");
    }

    static void anUnknownFailureIsRetriedOnlyWhenConfigured(Env e) {
        Node off = new Node(e, "node-a", settings("true", "3", "false"), () -> new IllegalStateException("odd"));
        long id = accept(e, "d1");
        off.job.run(id, event(e, id));
        assertEquals(RetryState.NOT_RETRYABLE, row(off, id).state());

        Node on = new Node(e, "node-a", settings("true", "3", "true"), () -> new IllegalStateException("odd"));
        long id2 = accept(e, "d2");
        on.job.run(id2, event(e, id2));
        assertEquals(RetryState.SCHEDULED, row(on, id2).state());
    }

    static void withRetriesDisabledTheFailureIsFinalAndNothingIsScheduled(Env e) {
        Node n = new Node(e, "node-a", settings("false", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        assertEquals(RetryState.NOT_RETRYABLE, row(n, id).state());
        e.backoffPassed().run();
        assertEquals(0, n.dispatcher.dispatchDue().total());
        assertEquals(1, n.analysed);
    }

    static void aWorkflowCancelledWhileWaitingIsNotRetried(Env e) {
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        assertTrue(e.analyses().requeue(id), "an operator-style move back to PENDING");
        assertTrue(e.analyses().cancel(id, "operator"));
        e.backoffPassed().run();
        RetryDispatcher.Result r = n.dispatcher.dispatchDue();
        assertEquals(1, r.cancelled());
        assertEquals(RetryState.CANCELLED, row(n, id).state());
        assertEquals(RunStatus.CANCELLED, e.analyses().find(id).orElseThrow().status());
        assertEquals(1, n.analysed, "cancelled work never runs again");
    }

    // ---------------------------------------------------------------------------------------- restart and races

    static void retriesScheduledBeforeARestartAreStartedByTheNewProcess(Env e) {
        Node before = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        before.job.run(id, event(e, id));
        e.backoffPassed().run();

        Node after = new Node(e, "node-a", settings("true", "3", "false"), () -> null);
        assertEquals(1, after.dispatcher.dispatchDue().dispatched(), "a fresh process finds the stored retry");
        assertEquals(RunStatus.COMPLETED, e.analyses().find(id).orElseThrow().status());
        assertEquals(RetryState.SUCCEEDED, row(after, id).state());
        assertEquals(0, before.dispatcher.dispatchDue().total());
    }

    static void aRetryClaimedByAProcessThatDiedIsTakenOverAndRunOnce(Env e) {
        Node dead = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        dead.job.run(id, event(e, id));
        e.backoffPassed().run();
        assertEquals(1, dead.retries.claimDue(10, 300).size(), "node-a claims the retry and then dies before doing anything");

        Node other = new Node(e, "node-b", settings("true", "3", "false"), () -> null);
        assertEquals(0, other.dispatcher.dispatchDue().total(), "a fresh claim is respected");
        e.claimGoesStale().run();
        assertEquals(1, other.dispatcher.dispatchDue().dispatched());
        assertEquals(RunStatus.COMPLETED, e.analyses().find(id).orElseThrow().status());
        assertEquals(1, other.analysed);
    }

    static void twoInstancesNeverStartTheSameRetry(Env e) {
        Node a = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        a.job.run(id, event(e, id));
        e.backoffPassed().run();
        Node b = new Node(e, "node-b", settings("true", "3", "false"), () -> null);
        Node c = new Node(e, "node-c", settings("true", "3", "false"), () -> null);
        int total = b.dispatcher.dispatchDue().dispatched() + c.dispatcher.dispatchDue().dispatched();
        assertEquals(1, total);
        assertEquals(1, b.analysed + c.analysed);
    }

    // ---------------------------------------------------------------------------------------------- leases

    static void aWorkerThatLostItsLeaseSchedulesNoRetry(Env e) {
        long id = accept(e, "d1");
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> {
            // while the attempt runs, its lease runs out and another instance recovers the run
            e.expireLease().accept(LeaseKeys.analysis(id));
            e.leases().acquire(LeaseKeys.analysis(id), "node-b", Duration.ofMinutes(5)).orElseThrow();
            e.analyses().interrupt(id, "INTERRUPTED: recovered");
            return timeout();
        });
        n.job.run(id, event(e, id));

        assertTrue(n.retries.find(RetryKind.ANALYSIS, id).isEmpty(), "a stale worker schedules nothing");
        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status(), "the recovery stands");
        assertEquals("INTERRUPTED: recovered", r.error());
        e.backoffPassed().run();
        assertEquals(0, n.dispatcher.dispatchDue().total());
    }

    static void aRetryOfALeasedRunWaitsUntilTheLeaseHolderIsDone(Env e) {
        Node n = new Node(e, "node-a", settings("true", "3", "false"), () -> timeout());
        long id = accept(e, "d1");
        n.job.run(id, event(e, id));
        e.backoffPassed().run();
        // another instance holds a live lease on the run when the retry comes due
        e.leases().acquire(LeaseKeys.analysis(id), "node-b", Duration.ofMinutes(5)).orElseThrow();
        Node retrier = new Node(e, "node-c", settings("true", "3", "false"), () -> null);
        retrier.dispatcher.dispatchDue();
        assertEquals(0, retrier.analysed, "the lease is respected: the retry does not run beside its holder");
        assertEquals(RunStatus.PENDING, e.analyses().find(id).orElseThrow().status(), "requeued, waiting for the holder");
    }
}
