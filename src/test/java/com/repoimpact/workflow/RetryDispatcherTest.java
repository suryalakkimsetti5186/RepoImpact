package com.repoimpact.workflow;

import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunStatus;
import com.repoimpact.tia.TestImpactRunner;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongFunction;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The dispatcher against in-memory stores and a hand-moved clock: every branch, nothing sleeps. */
class RetryDispatcherTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock);
    private final InMemoryRetryStore retries = new InMemoryRetryStore(clock, null);
    /** A long stale limit, so the ten minutes each test moves the clock never make a live claim look abandoned. */
    private final RetrySettings settings = RetrySettings.parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "86400");
    private final List<Long> started = new ArrayList<>();
    private RuntimeException startFailure;
    private TestImpactRunner.Start tia = TestImpactRunner.Start.STARTED;
    private CommentScheduler.Scheduled comment = CommentScheduler.Scheduled.QUEUED;
    private Predicate<RunRecord> superseded = run -> false;
    private final List<Long> recomputed = new ArrayList<>();

    private RetryDispatcher dispatcher;

    RetryDispatcherTest() {
        LongFunction<TestImpactRunner.Start> recompute = id -> {
            recomputed.add(id);
            return tia;
        };
        dispatcher = new RetryDispatcher(retries, analyses, run -> {
            if (startFailure != null) {
                throw startFailure;
            }
            started.add(run.id());
        }, recompute, id -> comment, run -> superseded.test(run), settings);
    }

    private static RetryDecision scheduled(int attempt) {
        return new RetryDecision(attempt, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 30, "NETWORK_TIMEOUT", "IOException");
    }

    private long failedAnalysis(String delivery) {
        long id = analyses.accept(com.repoimpact.store.StoreFixtures.pullRequest(delivery)).runId();
        analyses.markRunning(id);
        analyses.fail(id, "boom", null);
        return id;
    }

    private void due(RetryKind kind, long run, int attempt) {
        retries.record(kind, run, scheduled(attempt), null);
        clock.advance(Duration.ofMinutes(10));
    }

    private RetryState state(RetryKind kind, long run) {
        return retries.find(kind, run).orElseThrow().state();
    }

    @Test
    void nothingHappensBeforeTheBackoffHasPassed() {
        long id = failedAnalysis("d1");
        retries.record(RetryKind.ANALYSIS, id, scheduled(1), null);
        assertEquals(0, dispatcher.dispatchDue().total());
        assertEquals(RunStatus.FAILED, analyses.find(id).orElseThrow().status());
        assertTrue(started.isEmpty());
    }

    @Test
    void aFailedAnalysisGoesThroughTheNormalRequeueAndIsStarted() {
        long id = failedAnalysis("d1");
        due(RetryKind.ANALYSIS, id, 1);
        RetryDispatcher.Result r = dispatcher.dispatchDue();
        assertEquals(1, r.dispatched());
        assertEquals(List.of(id), started);
        assertEquals(RunStatus.PENDING, analyses.find(id).orElseThrow().status(), "FAILED became PENDING only through requeue");
        assertEquals(RetryState.DISPATCHED, state(RetryKind.ANALYSIS, id));
    }

    @Test
    void aDueRetryIsHandedOutOnceEvenWhenTwoDispatchersRun() {
        long id = failedAnalysis("d1");
        due(RetryKind.ANALYSIS, id, 1);
        RetryDispatcher other = new RetryDispatcher(retries, analyses, run -> started.add(run.id()), x -> tia, x -> comment, null, settings);
        assertEquals(1, dispatcher.dispatchDue().dispatched());
        assertEquals(0, other.dispatchDue().total());
        assertEquals(List.of(id), started);
    }

    @Test
    void aPendingRunIsStartedWithoutAnotherRequeue() {
        long id = failedAnalysis("d1");
        analyses.requeue(id);
        due(RetryKind.ANALYSIS, id, 1);
        assertEquals(1, dispatcher.dispatchDue().dispatched());
        assertEquals(List.of(id), started);
    }

    @Test
    void aRunThatIsAlreadyRunningKeepsItsClaimAndIsNotStartedTwice() {
        long id = failedAnalysis("d1");
        analyses.requeue(id);
        analyses.markRunning(id);
        due(RetryKind.ANALYSIS, id, 1);
        RetryDispatcher.Result r = dispatcher.dispatchDue();
        assertEquals(1, r.inProgress());
        assertTrue(started.isEmpty());
        assertEquals(RetryState.DISPATCHED, state(RetryKind.ANALYSIS, id));
    }

    @Test
    void aRunThatCompletedMeanwhileMarksTheRetrySucceeded() {
        long id = failedAnalysis("d1");
        analyses.requeue(id);
        analyses.markRunning(id);
        analyses.complete(id, com.repoimpact.store.StoreFixtures.sampleImpact());
        due(RetryKind.ANALYSIS, id, 1);
        assertEquals(1, dispatcher.dispatchDue().succeeded());
        assertEquals(RetryState.SUCCEEDED, state(RetryKind.ANALYSIS, id));
        assertTrue(started.isEmpty());
    }

    @Test
    void aCancelledWorkflowCancelsItsRetryAndNothingRuns() {
        long id = analyses.accept(com.repoimpact.store.StoreFixtures.pullRequest("d1")).runId();
        assertTrue(analyses.cancel(id, "operator"));
        due(RetryKind.ANALYSIS, id, 1);
        assertEquals(1, dispatcher.dispatchDue().cancelled());
        assertEquals(RetryState.CANCELLED, state(RetryKind.ANALYSIS, id));
        assertEquals("CANCELLED: WORKFLOW_CANCELLED", retries.find(RetryKind.ANALYSIS, id).orElseThrow().reason());
        assertEquals(RunStatus.CANCELLED, analyses.find(id).orElseThrow().status(), "a cancelled run is never revived");
        assertTrue(started.isEmpty());
    }

    @Test
    void anInterruptedRunIsNotRetriedAutomatically() {
        long id = analyses.accept(com.repoimpact.store.StoreFixtures.pullRequest("d1")).runId();
        analyses.markRunning(id);
        analyses.interrupt(id, "lease expired");
        due(RetryKind.ANALYSIS, id, 1);
        assertEquals(1, dispatcher.dispatchDue().cancelled());
        assertEquals("CANCELLED: RUN_INTERRUPTED", retries.find(RetryKind.ANALYSIS, id).orElseThrow().reason());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void aSupersededRunIsNotRetried() {
        long id = failedAnalysis("d1");
        superseded = run -> true;
        due(RetryKind.ANALYSIS, id, 1);
        assertEquals(1, dispatcher.dispatchDue().cancelled());
        assertEquals("CANCELLED: SUPERSEDED", retries.find(RetryKind.ANALYSIS, id).orElseThrow().reason());
        assertEquals(RunStatus.FAILED, analyses.find(id).orElseThrow().status());
        assertTrue(started.isEmpty());
    }

    @Test
    void aMissingRunCancelsTheRetry() {
        due(RetryKind.ANALYSIS, 4242, 1);
        assertEquals(1, dispatcher.dispatchDue().cancelled());
        assertEquals("CANCELLED: RUN_MISSING", retries.find(RetryKind.ANALYSIS, 4242).orElseThrow().reason());
    }

    @Test
    void fullWorkersPostponeTheRetryWithoutUsingAnAttempt() {
        long id = failedAnalysis("d1");
        due(RetryKind.ANALYSIS, id, 2);
        startFailure = new RejectedExecutionException("full");
        RetryDispatcher.Result r = dispatcher.dispatchDue();
        assertEquals(1, r.rescheduled());
        RetryRecord rec = retries.find(RetryKind.ANALYSIS, id).orElseThrow();
        assertEquals(RetryState.SCHEDULED, rec.state());
        assertEquals(2, rec.attempt());
        assertEquals(0, dispatcher.dispatchDue().total(), "it waits");
        clock.advance(Duration.ofMinutes(10));
        startFailure = null;
        assertEquals(1, dispatcher.dispatchDue().dispatched());
        assertEquals(List.of(id), started);
    }

    @Test
    void anUnexpectedErrorEndsTheRetryInsteadOfLoopingForever() {
        long id = failedAnalysis("d1");
        due(RetryKind.ANALYSIS, id, 1);
        startFailure = new IllegalStateException("secret-token-123");
        RetryDispatcher.Result r = dispatcher.dispatchDue();
        assertEquals(1, r.cancelled());
        RetryRecord rec = retries.find(RetryKind.ANALYSIS, id).orElseThrow();
        assertEquals(RetryState.CANCELLED, rec.state());
        assertEquals("CANCELLED: DISPATCH_ERROR", rec.reason());
        assertEquals(0, dispatcher.dispatchDue().total());
    }

    @Test
    void aStoreFailureWhileLookingForRetriesIsSwallowed() {
        RetryDispatcher broken = new RetryDispatcher(new InMemoryRetryStore(clock, null) {
            @Override
            public List<RetryRecord> claimDue(int limit, long staleDispatchSeconds) {
                throw new IllegalStateException("db down");
            }
        }, analyses, run -> { }, x -> tia, x -> comment, null, settings);
        assertEquals(0, broken.dispatchDue().total());
    }

    @Test
    void testImpactRetriesFollowTheRunnersAnswer() {
        due(RetryKind.TEST_IMPACT, 1, 1);
        assertEquals(1, dispatcher.dispatchDue().dispatched());
        assertEquals(List.of(1L), recomputed);
        assertEquals(RetryState.DISPATCHED, state(RetryKind.TEST_IMPACT, 1));

        tia = TestImpactRunner.Start.ALREADY_RUNNING;
        due(RetryKind.TEST_IMPACT, 2, 1);
        assertEquals(1, dispatcher.dispatchDue().inProgress());

        tia = TestImpactRunner.Start.BUSY;
        due(RetryKind.TEST_IMPACT, 3, 1);
        assertEquals(1, dispatcher.dispatchDue().rescheduled());
        assertEquals(RetryState.SCHEDULED, state(RetryKind.TEST_IMPACT, 3));

        tia = TestImpactRunner.Start.NOT_FOUND;
        due(RetryKind.TEST_IMPACT, 4, 1);
        dispatcher.dispatchDue();
        assertEquals(RetryState.CANCELLED, state(RetryKind.TEST_IMPACT, 4));

        tia = TestImpactRunner.Start.NOT_READY;
        due(RetryKind.TEST_IMPACT, 5, 1);
        dispatcher.dispatchDue();
        assertEquals("CANCELLED: RUN_NOT_COMPLETED", retries.find(RetryKind.TEST_IMPACT, 5).orElseThrow().reason());
    }

    @Test
    void commentRetriesGoThroughTheSchedulerSoTheyAreCoalescedAndNeverPostedDirectly() {
        due(RetryKind.COMMENT, 1, 1);
        assertEquals(1, dispatcher.dispatchDue().dispatched());

        comment = CommentScheduler.Scheduled.COALESCED;
        due(RetryKind.COMMENT, 2, 1);
        assertEquals(1, dispatcher.dispatchDue().inProgress());

        comment = CommentScheduler.Scheduled.REJECTED;
        due(RetryKind.COMMENT, 3, 1);
        assertEquals(1, dispatcher.dispatchDue().rescheduled());

        comment = CommentScheduler.Scheduled.DISABLED;
        due(RetryKind.COMMENT, 4, 1);
        dispatcher.dispatchDue();
        assertEquals("CANCELLED: COMMENTS_DISABLED", retries.find(RetryKind.COMMENT, 4).orElseThrow().reason());
    }

    @Test
    void anExecutionRecordIsNeverRunAgain() {
        retries.record(RetryKind.EXECUTION, 1, scheduled(1), null); // cannot be produced by the policy; defensive
        clock.advance(Duration.ofMinutes(10));
        assertEquals(1, dispatcher.dispatchDue().cancelled());
        assertEquals("CANCELLED: EXECUTIONS_NEVER_RETRIED", retries.find(RetryKind.EXECUTION, 1).orElseThrow().reason());
        assertTrue(started.isEmpty() && recomputed.isEmpty());
    }

    @Test
    void aClaimOfADeadInstanceIsPickedUpAgainAfterTheStaleLimit() {
        long id = failedAnalysis("d1");
        due(RetryKind.ANALYSIS, id, 1);
        startFailure = null;
        assertEquals(1, dispatcher.dispatchDue().dispatched());
        // the instance died before the run began: the run is PENDING, the retry DISPATCHED
        assertEquals(0, dispatcher.dispatchDue().total(), "a fresh claim is left alone");
        clock.advance(settings.staleDispatch().plusSeconds(1));
        assertEquals(1, dispatcher.dispatchDue().dispatched(), "after the stale limit another instance starts it");
        assertEquals(List.of(id, id), started);
    }
}
