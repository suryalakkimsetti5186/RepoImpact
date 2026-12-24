package com.repoimpact.workflow;

import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.StoreFixtures;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An operator cancels a retry at the worst moments: after the dispatcher claimed it, before and after the requeue. */
class RetryDispatcherCancelRaceTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryRetryStore retries = new InMemoryRetryStore(clock, null);
    private final RetrySettings settings = RetrySettings.parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "86400");
    private final List<Long> started = new ArrayList<>();
    private final MetricsRegistry metrics = new MetricsRegistry();

    /** Runs {@code beforeFind} once, on the first lookup of a run (the dispatcher reads the run right after claiming). */
    private static final class Hooked extends InMemoryAnalysisStore {
        Runnable beforeFind;
        Runnable afterRequeue;

        Hooked(java.time.Clock clock) {
            super(clock);
        }

        @Override
        public Optional<RunRecord> find(long runId) {
            Runnable r = beforeFind;
            beforeFind = null;
            if (r != null) {
                r.run();
            }
            return super.find(runId);
        }

        @Override
        public boolean requeue(long runId) {
            boolean ok = super.requeue(runId);
            Runnable r = afterRequeue;
            afterRequeue = null;
            if (ok && r != null) {
                r.run();
            }
            return ok;
        }
    }

    private final Hooked analyses = new Hooked(clock);

    private RetryDispatcher dispatcher() {
        RetryDispatcher d = new RetryDispatcher(retries, analyses, run -> started.add(run.id()),
                id -> com.repoimpact.tia.TestImpactRunner.Start.STARTED, id -> CommentScheduler.Scheduled.QUEUED, run -> false, settings);
        d.setMetrics(metrics);
        return d;
    }

    private long failedWithDueRetry(String delivery) {
        long id = analyses.accept(StoreFixtures.pullRequest(delivery)).runId();
        analyses.markRunning(id);
        analyses.fail(id, "boom", null);
        retries.record(RetryKind.ANALYSIS, id, new RetryDecision(1, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 30,
                "NETWORK_TIMEOUT", "IOException"), null);
        clock.advance(Duration.ofMinutes(10));
        return id;
    }

    @Test
    void aRetryCancelledAfterTheClaimButBeforeTheRequeueNeverRunsAndTheRunStaysFailed() {
        long id = failedWithDueRetry("d1");
        analyses.beforeFind = () -> assertTrue(retries.cancel(RetryKind.ANALYSIS, id, "OPERATOR_CANCELLED"));
        RetryDispatcher.Result r = dispatcher().dispatchDue();
        assertEquals(0, r.dispatched());
        assertTrue(started.isEmpty());
        assertEquals(RunStatus.FAILED, analyses.find(id).orElseThrow().status());
        assertEquals(RetryState.CANCELLED, retries.find(RetryKind.ANALYSIS, id).orElseThrow().state());
        assertEquals(0, metrics.counter(Metrics.RETRIES_DISPATCHED, "analysis"));
    }

    @Test
    void aRetryCancelledRightAfterTheRequeueDoesNotStartAndTheOrphanIsCancelled() {
        long id = failedWithDueRetry("d1");
        analyses.afterRequeue = () -> assertTrue(retries.cancel(RetryKind.ANALYSIS, id, "OPERATOR_CANCELLED"));
        RetryDispatcher.Result r = dispatcher().dispatchDue();
        assertEquals(0, r.dispatched());
        assertEquals(1, r.cancelled());
        assertTrue(started.isEmpty(), "the retry must not execute");
        assertEquals(RunStatus.CANCELLED, analyses.find(id).orElseThrow().status(), "no PENDING orphan is left for a restart to pick up");
    }

    @Test
    void anUncancelledRetryStillStartsAndIsCounted() {
        long id = failedWithDueRetry("d1");
        RetryDispatcher.Result r = dispatcher().dispatchDue();
        assertEquals(1, r.dispatched());
        assertEquals(List.of(id), started);
        assertEquals(1, metrics.counter(Metrics.RETRIES_DISPATCHED, "analysis"));
    }

    @Test
    void aCancelledRetryIsNeverClaimedAgain() {
        long id = failedWithDueRetry("d1");
        assertTrue(retries.cancel(RetryKind.ANALYSIS, id, "OPERATOR_CANCELLED"));
        assertEquals(0, dispatcher().dispatchDue().total());
        assertTrue(started.isEmpty());
        assertEquals(RunStatus.FAILED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void aCancelledRunsRetryIsCancelledWithoutStarting() {
        long id = failedWithDueRetry("d1");
        analyses.requeue(id);
        assertTrue(analyses.cancel(id, "by alice"));
        RetryDispatcher.Result r = dispatcher().dispatchDue();
        assertEquals(0, r.dispatched());
        assertTrue(started.isEmpty());
        assertEquals(RunStatus.CANCELLED, analyses.find(id).orElseThrow().status());
        assertEquals(RetryState.CANCELLED, retries.find(RetryKind.ANALYSIS, id).orElseThrow().state());
    }
}
