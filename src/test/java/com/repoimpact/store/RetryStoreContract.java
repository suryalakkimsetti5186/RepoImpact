package com.repoimpact.store;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5c: persisted retry state, for every store implementation. {@code backoffPassed} makes every SCHEDULED retry
 * due and {@code claimGoesStale} makes every DISPATCHED claim older than any stale limit used here, so no test sleeps.
 */
final class RetryStoreContract {

    record Env(RetryStore retries, LeaseStore leases, Runnable backoffPassed, Runnable claimGoesStale, Consumer<String> expireLease) {
    }

    static final long STALE = 300;

    private RetryStoreContract() {
    }

    static RetryDecision scheduled(int attempt, long delay) {
        return new RetryDecision(attempt, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, delay, "NETWORK_TIMEOUT", "IOException");
    }

    static RetryDecision ended(int attempt, RetryState state) {
        return new RetryDecision(attempt, 3, FailureCategory.PERMANENT, state, 0, "AUTHENTICATION", "IOException");
    }

    private static RetryRecord record(Env e, RetryKind kind, long run, int attempt) {
        return e.retries().record(kind, run, scheduled(attempt, 30), null);
    }

    // ------------------------------------------------------------------------------------------------------ record

    static void aFailureIsRecordedWithItsCategoryAttemptAndDueTime(Env e) {
        RetryRecord r = record(e, RetryKind.ANALYSIS, 1, 1);
        assertEquals(RetryState.SCHEDULED, r.state());
        assertEquals(1, r.attempt());
        assertEquals(3, r.maxAttempts());
        assertEquals(FailureCategory.TRANSIENT, r.category());
        assertEquals("IOException: NETWORK_TIMEOUT", r.reason());
        assertNotNull(r.nextRetryAt());
        assertTrue(r.nextRetryAt().isAfter(r.createdAt()), "the retry is due in the future");
        assertEquals(r, e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow());
        assertTrue(e.retries().find(RetryKind.ANALYSIS, 2).isEmpty());
        assertTrue(e.retries().find(RetryKind.COMMENT, 1).isEmpty(), "the kind is part of the key");
    }

    static void aSecondFailureReplacesTheRecordInsteadOfAddingOne(Env e) {
        RetryRecord first = record(e, RetryKind.ANALYSIS, 1, 1);
        RetryRecord second = e.retries().record(RetryKind.ANALYSIS, 1, ended(2, RetryState.EXHAUSTED), null);
        assertEquals(RetryState.EXHAUSTED, second.state());
        assertEquals(2, second.attempt());
        assertNull(second.nextRetryAt(), "nothing is due once the retries have ended");
        assertEquals(first.createdAt(), second.createdAt(), "the record keeps its creation time");
        assertEquals(1, e.retries().byState(RetryState.EXHAUSTED, 10).size());
        assertEquals(0, e.retries().byState(RetryState.SCHEDULED, 10).size());
    }

    static void aRecordThatIsNotScheduledHasNoDueTimeAndIsNeverClaimed(Env e) {
        e.retries().record(RetryKind.ANALYSIS, 1, ended(1, RetryState.NOT_RETRYABLE), null);
        e.retries().record(RetryKind.ANALYSIS, 2, ended(3, RetryState.EXHAUSTED), null);
        e.backoffPassed().run();
        e.claimGoesStale().run();
        assertTrue(e.retries().claimDue(10, STALE).isEmpty());
        assertNull(e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow().nextRetryAt());
    }

    // ---------------------------------------------------------------------------------------------------- attempts

    static void theNextFailureContinuesFromTheAttemptInProgress(Env e) {
        assertEquals(0, e.retries().attemptsInProgress(RetryKind.ANALYSIS, 1), "no record: this is the first attempt");
        record(e, RetryKind.ANALYSIS, 1, 1);
        assertEquals(0, e.retries().attemptsInProgress(RetryKind.ANALYSIS, 1), "scheduled but not started");
        e.backoffPassed().run();
        e.retries().claimDue(10, STALE);
        assertEquals(1, e.retries().attemptsInProgress(RetryKind.ANALYSIS, 1), "the retry is running");
        e.retries().record(RetryKind.ANALYSIS, 1, ended(2, RetryState.EXHAUSTED), null);
        assertEquals(0, e.retries().attemptsInProgress(RetryKind.ANALYSIS, 1), "an old finished record starts a new sequence");
    }

    // ----------------------------------------------------------------------------------------------------- claiming

    static void aRetryIsClaimedOnlyOnceItsBackoffHasPassed(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 1);
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "still backing off");
        e.backoffPassed().run();
        List<RetryRecord> claimed = e.retries().claimDue(10, STALE);
        assertEquals(1, claimed.size());
        assertEquals(RetryState.DISPATCHED, claimed.get(0).state());
        assertEquals(1, claimed.get(0).attempt());
        assertEquals(RetryState.DISPATCHED, e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow().state());
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "a claimed retry is not handed out again");
    }

    static void claimingIsBoundedAndTakesTheOldestFirst(Env e) {
        for (long run = 1; run <= 5; run++) {
            record(e, RetryKind.ANALYSIS, run, 1);
        }
        e.backoffPassed().run();
        assertEquals(2, e.retries().claimDue(2, STALE).size());
        assertEquals(2, e.retries().claimDue(2, STALE).size());
        assertEquals(1, e.retries().claimDue(2, STALE).size());
        assertTrue(e.retries().claimDue(2, STALE).isEmpty());
        assertEquals(5, e.retries().byState(RetryState.DISPATCHED, 10).size());
    }

    static void aClaimThatNobodyFinishedIsReclaimedAfterTheStaleLimit(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 1);
        e.backoffPassed().run();
        assertEquals(1, e.retries().claimDue(10, STALE).size());
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "a fresh claim belongs to its claimer");
        e.claimGoesStale().run();
        List<RetryRecord> again = e.retries().claimDue(10, STALE);
        assertEquals(1, again.size(), "the claimer died: another instance takes over");
        assertEquals(1, again.get(0).attempt(), "taking over does not count as another attempt");
        assertTrue(e.retries().claimDue(10, STALE).isEmpty());
    }

    static void touchKeepsALiveClaimFromGoingStale(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 1);
        e.backoffPassed().run();
        e.retries().claimDue(10, STALE);
        e.claimGoesStale().run();
        assertTrue(e.retries().touch(RetryKind.ANALYSIS, 1));
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "the attempt is still in progress");
        assertFalse(e.retries().touch(RetryKind.ANALYSIS, 99));
        record(e, RetryKind.COMMENT, 1, 1);
        assertFalse(e.retries().touch(RetryKind.COMMENT, 1), "only a claimed retry can be touched");
    }

    static void concurrentClaimersNeverReceiveTheSameRetry(Env e) throws Exception {
        for (long run = 1; run <= 20; run++) {
            record(e, RetryKind.ANALYSIS, run, 1);
        }
        e.backoffPassed().run();
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<List<RetryRecord>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return e.retries().claimDue(20, STALE);
                }));
            }
            go.countDown();
            List<Long> seen = new ArrayList<>();
            for (Future<List<RetryRecord>> f : futures) {
                for (RetryRecord r : f.get(30, TimeUnit.SECONDS)) {
                    seen.add(r.runId());
                }
            }
            assertEquals(20, seen.size(), "every retry is claimed");
            assertEquals(20, seen.stream().distinct().count(), "and by one claimer only: " + seen);
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------------------------------------ the outcomes

    static void onlyAClaimedRetryCanSucceed(Env e) {
        assertFalse(e.retries().markSucceeded(RetryKind.ANALYSIS, 1), "no record: a first attempt that went well");
        record(e, RetryKind.ANALYSIS, 1, 1);
        assertFalse(e.retries().markSucceeded(RetryKind.ANALYSIS, 1), "not started yet");
        e.backoffPassed().run();
        e.retries().claimDue(10, STALE);
        assertTrue(e.retries().markSucceeded(RetryKind.ANALYSIS, 1));
        assertEquals(RetryState.SUCCEEDED, e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow().state());
        assertFalse(e.retries().markSucceeded(RetryKind.ANALYSIS, 1), "already done");
    }

    static void aRetryIsCancelledWhileScheduledOrRunningButNotAfterItEnded(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 1);
        assertTrue(e.retries().cancel(RetryKind.ANALYSIS, 1, "WORKFLOW_CANCELLED"));
        RetryRecord r = e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow();
        assertEquals(RetryState.CANCELLED, r.state());
        assertEquals("CANCELLED: WORKFLOW_CANCELLED", r.reason());
        assertNull(r.nextRetryAt());
        e.backoffPassed().run();
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "a cancelled retry never runs");
        assertFalse(e.retries().cancel(RetryKind.ANALYSIS, 1, "AGAIN"), "already finished");

        record(e, RetryKind.ANALYSIS, 2, 1);
        e.backoffPassed().run();
        e.retries().claimDue(10, STALE);
        assertTrue(e.retries().cancel(RetryKind.ANALYSIS, 2, "SUPERSEDED"), "a claimed retry can still be cancelled");

        e.retries().record(RetryKind.ANALYSIS, 3, ended(3, RetryState.EXHAUSTED), null);
        assertFalse(e.retries().cancel(RetryKind.ANALYSIS, 3, "LATE"), "an exhausted record stays as it is");
        assertEquals(RetryState.EXHAUSTED, e.retries().find(RetryKind.ANALYSIS, 3).orElseThrow().state());
        assertFalse(e.retries().cancel(RetryKind.ANALYSIS, 99, "NONE"));
    }

    static void aRescheduledRetryWaitsAgainWithoutUsingAnAttempt(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 2);
        assertFalse(e.retries().reschedule(RetryKind.ANALYSIS, 1, 30), "only a claimed retry can be put back");
        e.backoffPassed().run();
        e.retries().claimDue(10, STALE);
        assertTrue(e.retries().reschedule(RetryKind.ANALYSIS, 1, 30));
        RetryRecord r = e.retries().find(RetryKind.ANALYSIS, 1).orElseThrow();
        assertEquals(RetryState.SCHEDULED, r.state());
        assertEquals(2, r.attempt(), "nothing ran, so the attempt count is unchanged");
        assertNotNull(r.nextRetryAt());
        assertTrue(e.retries().claimDue(10, STALE).isEmpty(), "it waits again");
        e.backoffPassed().run();
        assertEquals(1, e.retries().claimDue(10, STALE).size());
    }

    static void recordsCanBeListedByState(Env e) {
        record(e, RetryKind.ANALYSIS, 1, 1);
        record(e, RetryKind.COMMENT, 1, 1);
        e.retries().record(RetryKind.TEST_IMPACT, 1, ended(1, RetryState.NOT_RETRYABLE), null);
        assertEquals(2, e.retries().byState(RetryState.SCHEDULED, 10).size());
        assertEquals(1, e.retries().byState(RetryState.SCHEDULED, 1).size(), "bounded");
        assertEquals(1, e.retries().byState(RetryState.NOT_RETRYABLE, 10).size());
        assertEquals(0, e.retries().byState(RetryState.SUCCEEDED, 10).size());
    }

    // ----------------------------------------------------------------------------------------------------- fencing

    static void aRetryIsScheduledOnlyByTheCurrentLeaseOwner(Env e) {
        Lease mine = e.leases().acquire(LeaseKeys.analysis(1), "worker-a", Duration.ofHours(1)).orElseThrow();
        RetryRecord r = e.retries().record(RetryKind.ANALYSIS, 1, scheduled(1, 30), mine);
        assertEquals(RetryState.SCHEDULED, r.state());
    }

    static void aStaleWorkerCannotScheduleARetry(Env e) {
        Lease old = e.leases().acquire(LeaseKeys.analysis(1), "worker-a", Duration.ofHours(1)).orElseThrow();
        e.expireLease().accept(LeaseKeys.analysis(1));
        Lease fresh = e.leases().acquire(LeaseKeys.analysis(1), "worker-b", Duration.ofHours(1)).orElseThrow();
        assertThrows(LeaseLostException.class, () -> e.retries().record(RetryKind.ANALYSIS, 1, scheduled(1, 30), old));
        assertTrue(e.retries().find(RetryKind.ANALYSIS, 1).isEmpty(), "the refused write left nothing behind");
        assertEquals(RetryState.SCHEDULED, e.retries().record(RetryKind.ANALYSIS, 1, scheduled(1, 30), fresh).state());
    }

    static void aLapsedLeaseCannotScheduleARetryEvenWithNoSuccessor(Env e) {
        Lease old = e.leases().acquire(LeaseKeys.analysis(1), "worker-a", Duration.ofHours(1)).orElseThrow();
        e.expireLease().accept(LeaseKeys.analysis(1));
        assertThrows(LeaseLostException.class, () -> e.retries().record(RetryKind.ANALYSIS, 1, scheduled(1, 30), old));
        assertTrue(e.retries().find(RetryKind.ANALYSIS, 1).isEmpty());
    }
}
