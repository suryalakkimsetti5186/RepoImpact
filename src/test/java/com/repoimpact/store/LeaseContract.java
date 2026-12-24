package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5b: leases and fenced writes, for every store implementation. {@code expire} makes the named lease (at least)
 * run out: the in-memory implementations move their clock, the JDBC ones edit the row, so no test sleeps.
 */
final class LeaseContract {

    record Env(LeaseStore leases, AnalysisStore analyses, TestExecutionStore executions, TestImpactStore testImpact,
               WorkflowHistory history, Consumer<String> expire) {
    }

    private static final Duration TTL = Duration.ofSeconds(120);
    private static final String KEY = LeaseKeys.analysis(1);

    private LeaseContract() {
    }

    private static long analysis(Env e, String delivery) {
        return e.analyses().accept(StoreContract.pullRequest(delivery)).runId();
    }

    private static long execution(Env e, String delivery) {
        long analysis = TiaStoreContract.newRun(e.analyses(), delivery);
        return e.executions().enqueue(TestExecutionStoreContract.queued(analysis)).run().id();
    }

    // ---------------------------------------------------------------------------------------------- the lease itself

    static void aLeaseIsCreatedWithItsOwnerAndAnExpiryInTheFuture(Env e) {
        Lease lease = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        assertEquals(KEY, lease.key());
        assertEquals("node-a/1", lease.owner());
        assertNotNull(lease.expiresAt());
        LeaseStore.Info info = e.leases().find(KEY).orElseThrow();
        assertEquals("node-a/1", info.lease().owner());
        assertFalse(info.expired());
        assertTrue(e.leases().isHeld(lease));
    }

    static void aValidLeaseCannotBeTakenByAnotherOwner(Env e) {
        Lease first = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        assertTrue(e.leases().acquire(KEY, "node-b/1", TTL).isEmpty());
        assertTrue(e.leases().acquire(KEY, "node-a/2", TTL).isEmpty(), "even the same instance needs a new owner after release");
        assertTrue(e.leases().isHeld(first));
        assertEquals("node-a/1", e.leases().find(KEY).orElseThrow().lease().owner());
    }

    static void anExpiredLeaseIsTakenOverAndTheOldOwnerIsLockedOut(Env e) {
        Lease old = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        e.expire().accept(KEY);
        assertTrue(e.leases().find(KEY).orElseThrow().expired());
        assertFalse(e.leases().isHeld(old), "an expired lease is not held, even before anyone takes it over");

        Lease next = e.leases().acquire(KEY, "node-b/1", TTL).orElseThrow();
        assertEquals("node-b/1", next.owner());
        assertFalse(e.leases().isHeld(old));
        assertFalse(e.leases().renew(old, TTL), "the old owner can no longer renew");
        assertFalse(e.leases().release(old), "the old owner cannot release the new owner's lease");
        assertTrue(e.leases().isHeld(next));
    }

    static void onlyTheOwnerRenewsAndRenewalMovesTheExpiryForward(Env e) {
        Lease mine = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        Lease forged = new Lease(KEY, "node-b/1", mine.expiresAt());
        assertFalse(e.leases().renew(forged, TTL), "a different owner cannot renew");
        assertTrue(e.leases().renew(mine, TTL));
        assertTrue(e.leases().isHeld(mine));
        assertFalse(e.leases().renew(new Lease("ANALYSIS:999", "node-a/1", mine.expiresAt()), TTL), "no such lease");
    }

    static void aLapsedLeaseIsNeverRevivedByARenewal(Env e) {
        Lease lease = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        e.expire().accept(KEY);
        assertFalse(e.leases().renew(lease, TTL), "once it ran out it is gone, even if nobody took it over yet");
        assertFalse(e.leases().isHeld(lease));
        assertTrue(e.leases().acquire(KEY, "node-b/1", TTL).isPresent());
    }

    static void releaseIsOwnerCheckedAndFreesTheKey(Env e) {
        Lease mine = e.leases().acquire(KEY, "node-a/1", TTL).orElseThrow();
        assertFalse(e.leases().release(new Lease(KEY, "node-b/1", mine.expiresAt())));
        assertTrue(e.leases().isHeld(mine), "a wrong release changes nothing");
        assertTrue(e.leases().release(mine));
        assertTrue(e.leases().find(KEY).isEmpty());
        assertFalse(e.leases().release(mine), "releasing twice is harmless");
        assertTrue(e.leases().acquire(KEY, "node-b/1", TTL).isPresent());
    }

    static void leasesOfDifferentKeysDoNotInterfere(Env e) {
        Lease a = e.leases().acquire(LeaseKeys.analysis(1), "node-a/1", TTL).orElseThrow();
        Lease b = e.leases().acquire(LeaseKeys.execution(1), "node-b/1", TTL).orElseThrow();
        Lease c = e.leases().acquire(LeaseKeys.comment("Acme/Shop", 3), "node-c/1", TTL).orElseThrow();
        assertTrue(e.leases().isHeld(a) && e.leases().isHeld(b) && e.leases().isHeld(c));
        assertTrue(e.leases().acquire(LeaseKeys.comment("acme/shop", 3), "node-d/1", TTL).isEmpty(),
                "a repository name is compared without regard to case");
        assertTrue(e.leases().acquire(LeaseKeys.comment("acme/shop", 4), "node-d/1", TTL).isPresent());
    }

    static void aTtlOutsideTheAllowedRangeIsRefused(Env e) {
        assertThrows(IllegalArgumentException.class, () -> e.leases().acquire(KEY, "node-a/1", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> e.leases().acquire(KEY, "node-a/1", Duration.ofDays(2)));
    }

    /** Many competing owners at once: exactly one gets the lease, nobody gets an error. */
    static void concurrentClaimsOfOneKeyHaveExactlyOneWinner(Env e) throws Exception {
        int claimants = 12;
        ExecutorService pool = Executors.newFixedThreadPool(claimants);
        try {
            CountDownLatch ready = new CountDownLatch(claimants);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Optional<Lease>>> results = new ArrayList<>();
            for (int i = 0; i < claimants; i++) {
                String owner = "node-" + i + "/1";
                Callable<Optional<Lease>> task = () -> {
                    ready.countDown();
                    go.await();
                    return e.leases().acquire(KEY, owner, TTL);
                };
                results.add(pool.submit(task));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            int winners = 0;
            String winner = null;
            for (Future<Optional<Lease>> f : results) {
                Optional<Lease> got = f.get(30, TimeUnit.SECONDS);
                if (got.isPresent()) {
                    winners++;
                    winner = got.get().owner();
                }
            }
            assertEquals(1, winners, "two workers must never hold the same lease");
            assertEquals(winner, e.leases().find(KEY).orElseThrow().lease().owner());
        } finally {
            pool.shutdownNow();
        }
    }

    /** Many owners race for an EXPIRED lease: still exactly one wins the takeover. */
    static void concurrentTakeoversOfOneExpiredLeaseHaveExactlyOneWinner(Env e) throws Exception {
        e.leases().acquire(KEY, "dead/1", TTL).orElseThrow();
        e.expire().accept(KEY);
        int claimants = 12;
        ExecutorService pool = Executors.newFixedThreadPool(claimants);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Optional<Lease>>> results = new ArrayList<>();
            for (int i = 0; i < claimants; i++) {
                String owner = "node-" + i + "/1";
                results.add(pool.submit(() -> {
                    go.await();
                    return e.leases().acquire(KEY, owner, TTL);
                }));
            }
            go.countDown();
            int winners = 0;
            for (Future<Optional<Lease>> f : results) {
                if (f.get(30, TimeUnit.SECONDS).isPresent()) {
                    winners++;
                }
            }
            assertEquals(1, winners);
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------------------------------------- fenced analysis writes

    static void theOwnerCanRunAnAnalysisThroughItsWholeLifecycle(Env e) {
        long id = analysis(e, "d1");
        Lease lease = e.leases().acquire(LeaseKeys.analysis(id), "node-a/1", TTL).orElseThrow();
        e.analyses().markRunning(id, lease);
        assertEquals(RunStatus.RUNNING, e.analyses().find(id).orElseThrow().status());
        e.analyses().complete(id, StoreContract.sampleImpact(), lease);
        assertEquals(RunStatus.COMPLETED, e.analyses().find(id).orElseThrow().status());
    }

    static void aWorkerWithoutAValidLeaseCannotStartAnAnalysis(Env e) {
        long id = analysis(e, "d1");
        Lease lease = e.leases().acquire(LeaseKeys.analysis(id), "node-a/1", TTL).orElseThrow();
        e.expire().accept(lease.key());
        assertThrows(LeaseLostException.class, () -> e.analyses().markRunning(id, lease));
        assertEquals(RunStatus.PENDING, e.analyses().find(id).orElseThrow().status());
    }

    static void aStaleWorkerCannotCompleteAnAnalysisAnotherInstanceHasRecovered(Env e) {
        long id = analysis(e, "d1");
        String key = LeaseKeys.analysis(id);
        Lease stale = e.leases().acquire(key, "node-a/1", TTL).orElseThrow();
        e.analyses().markRunning(id, stale);

        e.expire().accept(key);                                          // node A stalls past its lease
        Lease recovery = e.leases().acquire(key, "node-b/1", TTL).orElseThrow();
        assertTrue(e.analyses().interrupt(id, "INTERRUPTED: recovered"));
        e.leases().release(recovery);

        assertThrows(LeaseLostException.class, () -> e.analyses().complete(id, StoreContract.sampleImpact(), stale));
        assertThrows(LeaseLostException.class, () -> e.analyses().fail(id, "late failure", stale));
        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status(), "the recovered outcome stands");
        assertEquals("INTERRUPTED: recovered", r.error());
        assertTrue(e.analyses().report(id).orElseThrow().changedMethods().isEmpty(), "no late report was stored");
    }

    static void aStaleWorkerCannotWriteWhileTheNewOwnerStillHoldsTheLease(Env e) {
        long id = analysis(e, "d1");
        String key = LeaseKeys.analysis(id);
        Lease stale = e.leases().acquire(key, "node-a/1", TTL).orElseThrow();
        e.analyses().markRunning(id, stale);
        e.expire().accept(key);
        Lease fresh = e.leases().acquire(key, "node-b/1", TTL).orElseThrow();

        assertThrows(LeaseLostException.class, () -> e.analyses().complete(id, StoreContract.sampleImpact(), stale));
        assertEquals(RunStatus.RUNNING, e.analyses().find(id).orElseThrow().status());
        e.analyses().complete(id, StoreContract.sampleImpact(), fresh);
        assertEquals(RunStatus.COMPLETED, e.analyses().find(id).orElseThrow().status());
    }

    static void aRefusedStaleWriteLeavesNoHistoryBehind(Env e) {
        long id = analysis(e, "d1");
        String key = LeaseKeys.analysis(id);
        Lease stale = e.leases().acquire(key, "node-a/1", TTL).orElseThrow();
        e.analyses().markRunning(id, stale);
        int before = e.history().forAnalysis(id).size();
        e.expire().accept(key);
        assertThrows(LeaseLostException.class, () -> e.analyses().fail(id, "late", stale));
        assertEquals(before, e.history().forAnalysis(id).size());
    }

    static void interruptOnlyAppliesToARunningAnalysisAndIsRecorded(Env e) {
        long pending = analysis(e, "p");
        long running = analysis(e, "r");
        e.analyses().markRunning(running);
        long done = analysis(e, "c");
        e.analyses().complete(done, StoreContract.sampleImpact());

        assertFalse(e.analyses().interrupt(pending, "x"));
        assertFalse(e.analyses().interrupt(done, "x"));
        assertFalse(e.analyses().interrupt(424242, "x"), "an unknown run is simply not changed");
        assertTrue(e.analyses().interrupt(running, "INTERRUPTED: lease expired"));
        assertFalse(e.analyses().interrupt(running, "INTERRUPTED: lease expired"), "the second recovery finds nothing to do");

        assertEquals(RunStatus.PENDING, e.analyses().find(pending).orElseThrow().status());
        assertEquals(RunStatus.COMPLETED, e.analyses().find(done).orElseThrow().status());
        RunRecord r = e.analyses().find(running).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status());
        assertNotNull(r.finishedAt());
        List<WorkflowEvent> events = e.history().forAnalysis(running);
        WorkflowEvent last = events.get(events.size() - 1);
        assertEquals("RUNNING", last.fromStatus());
        assertEquals("INTERRUPTED", last.toStatus());
    }

    static void runningListsOnlyRunningAnalysesOldestFirstAndBounded(Env e) {
        long a = analysis(e, "a");
        long b = analysis(e, "b");
        long c = analysis(e, "c");
        analysis(e, "never-started");
        e.analyses().markRunning(a);
        e.analyses().markRunning(b);
        e.analyses().markRunning(c);
        e.analyses().complete(b, StoreContract.sampleImpact());
        assertEquals(List.of(a, c), e.analyses().running(10).stream().map(RunRecord::id).toList());
        assertEquals(List.of(a), e.analyses().running(1).stream().map(RunRecord::id).toList());
    }

    // ---------------------------------------------------------------------------------------------- fenced execution writes

    static void aStaleWorkerCannotFinishAnExecutionAnotherInstanceHasRecovered(Env e) {
        long id = execution(e, "x1");
        String key = LeaseKeys.execution(id);
        Lease stale = e.leases().acquire(key, "node-a/1", TTL).orElseThrow();
        assertTrue(e.executions().markRunning(id, stale));

        e.expire().accept(key);
        Lease recovery = e.leases().acquire(key, "node-b/1", TTL).orElseThrow();
        assertTrue(e.executions().interrupt(id, "INTERRUPTED: recovered"));
        e.leases().release(recovery);

        assertThrows(LeaseLostException.class,
                () -> e.executions().finish(id, TestExecutionStoreContract.completed(), TestExecutionStoreContract.sampleResults(), stale));
        TestExecutionRun run = e.executions().find(id).orElseThrow();
        assertEquals(ExecutionStatus.INTERRUPTED, run.status());
        assertEquals(0, e.executions().results(id, null, 0, 10).total(), "no late results were stored");
    }

    static void aStaleWorkerCannotStartOrFinishAnExecutionWhileTheNewOwnerHoldsTheLease(Env e) {
        long id = execution(e, "x2");
        String key = LeaseKeys.execution(id);
        Lease stale = e.leases().acquire(key, "node-a/1", TTL).orElseThrow();
        e.expire().accept(key);
        Lease fresh = e.leases().acquire(key, "node-b/1", TTL).orElseThrow();

        assertThrows(LeaseLostException.class, () -> e.executions().markRunning(id, stale));
        assertEquals(ExecutionStatus.QUEUED, e.executions().find(id).orElseThrow().status());
        assertTrue(e.executions().markRunning(id, fresh));
        assertThrows(LeaseLostException.class,
                () -> e.executions().finish(id, TestExecutionStoreContract.completed(), List.of(), stale));
        assertEquals(ExecutionStatus.RUNNING, e.executions().find(id).orElseThrow().status());
        assertTrue(e.executions().finish(id, TestExecutionStoreContract.completed(), List.of(), fresh));
        assertEquals(ExecutionStatus.COMPLETED, e.executions().find(id).orElseThrow().status());
    }

    static void interruptAppliesToQueuedAndRunningExecutionsOnly(Env e) {
        long queued = execution(e, "q");
        long running = execution(e, "r");
        e.executions().markRunning(running);
        long done = execution(e, "d");
        e.executions().markRunning(done);
        e.executions().finish(done, TestExecutionStoreContract.completed(), List.of());

        assertEquals(List.of(queued, running), e.executions().active(10).stream().map(TestExecutionRun::id).sorted().toList());
        assertTrue(e.executions().interrupt(queued, "INTERRUPTED: lease expired"));
        assertTrue(e.executions().interrupt(running, "INTERRUPTED: lease expired"));
        assertFalse(e.executions().interrupt(done, "INTERRUPTED: lease expired"), "a finished run keeps its result");
        assertFalse(e.executions().interrupt(running, "again"));
        assertEquals(ExecutionStatus.INTERRUPTED, e.executions().find(queued).orElseThrow().status());
        assertEquals(ExecutionStatus.INTERRUPTED, e.executions().find(running).orElseThrow().status());
        assertEquals(ExecutionStatus.COMPLETED, e.executions().find(done).orElseThrow().status());
        assertTrue(e.executions().active(10).isEmpty());
    }

    // ---------------------------------------------------------------------------------------------- test impact runs

    static void aRunningTestImpactRunCanBeListedAndInterruptedOnce(Env e) {
        long analysis = TiaStoreContract.newRun(e.analyses(), "t1");
        e.analyses().complete(analysis, StoreContract.sampleImpact());
        String head = e.analyses().find(analysis).orElseThrow().headSha();
        e.testImpact().markRunning(analysis, head);
        assertEquals(List.of(analysis), e.testImpact().running(10).stream().map(TiaRun::analysisId).toList());
        assertTrue(e.testImpact().interrupt(analysis, "INTERRUPTED: lease expired"));
        assertFalse(e.testImpact().interrupt(analysis, "INTERRUPTED: lease expired"));
        assertTrue(e.testImpact().running(10).isEmpty());
        assertEquals(TiaStatus.INTERRUPTED, e.testImpact().findRun(analysis).orElseThrow().status());
    }
}
