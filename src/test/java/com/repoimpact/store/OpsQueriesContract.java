package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Phase 7.5d read queries and the cancel guarantees, run against every store implementation. */
final class OpsQueriesContract {

    private OpsQueriesContract() {
    }

    record Env(AnalysisStore analyses, TestExecutionStore executions, TestImpactStore testImpact, RetryStore retries) {
    }

    private static long pending(Env e, String delivery) {
        return e.analyses().accept(StoreFixtures.pullRequest(delivery)).runId();
    }

    static void countsByStatusGroupEveryStoreAndAreEmptyWhenNothingExists(Env e) {
        assertTrue(e.analyses().countByStatus().isEmpty() || e.analyses().countByStatus().values().stream().allMatch(v -> v == 0));
        assertTrue(e.executions().countByStatus().isEmpty() || e.executions().countByStatus().values().stream().allMatch(v -> v == 0));
        assertTrue(e.testImpact().countByStatus().isEmpty() || e.testImpact().countByStatus().values().stream().allMatch(v -> v == 0));
        assertTrue(e.retries().countByKindAndState().isEmpty());

        long a = pending(e, "d1");
        long b = pending(e, "d2");
        long c = pending(e, "d3");
        e.analyses().markRunning(b);
        e.analyses().cancel(c, "by test");
        Map<String, Long> counts = e.analyses().countByStatus();
        assertEquals(1L, counts.getOrDefault("PENDING", 0L).longValue());
        assertEquals(1L, counts.getOrDefault("RUNNING", 0L).longValue());
        assertEquals(1L, counts.getOrDefault("CANCELLED", 0L).longValue());
        assertTrue(a > 0);

        long run = e.executions().enqueue(new NewExecutionRun(a, "acme/shop", 3, "b".repeat(40), false, ExecutionStatus.QUEUED,
                null, List.of("shop.ATest#one()"))).run().id();
        assertEquals(1L, e.executions().countByStatus().getOrDefault("QUEUED", 0L).longValue());
        e.executions().markRunning(run);
        assertEquals(0L, e.executions().countByStatus().getOrDefault("QUEUED", 0L).longValue());
        assertEquals(1L, e.executions().countByStatus().getOrDefault("RUNNING", 0L).longValue());

        e.retries().record(RetryKind.ANALYSIS, a, new RetryDecision(1, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 30,
                "NETWORK_TIMEOUT", "IOException"), null);
        e.retries().record(RetryKind.COMMENT, a, new RetryDecision(3, 3, FailureCategory.TRANSIENT, RetryState.EXHAUSTED, 0,
                "NETWORK_TIMEOUT", "IOException"), null);
        Map<String, Long> retryCounts = e.retries().countByKindAndState();
        assertEquals(1L, retryCounts.get("ANALYSIS/SCHEDULED").longValue());
        assertEquals(1L, retryCounts.get("COMMENT/EXHAUSTED").longValue());
    }

    static void activeListsPendingAndRunningOldestFirstAndIsBounded(Env e) {
        long first = pending(e, "d1");
        long second = pending(e, "d2");
        long third = pending(e, "d3");
        long done = pending(e, "d4");
        e.analyses().markRunning(second);
        e.analyses().cancel(done, "by test");
        List<RunRecord> active = e.analyses().active(10);
        assertEquals(List.of(first, second, third), active.stream().map(RunRecord::id).toList());
        assertEquals(2, e.analyses().active(2).size());
        assertEquals(first, e.analyses().active(1).get(0).id());
    }

    static void concurrentCancelsHaveExactlyOneWinnerAndOneEvent(Env e, WorkflowHistory history) throws Exception {
        long id = pending(e, "d1");
        int n = 6;
        CountDownLatch go = new CountDownLatch(1);
        List<Boolean> results = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            ts[i] = new Thread(() -> {
                try {
                    go.await();
                    results.add(e.analyses().cancel(id, "by test"));
                } catch (Throwable t) {
                    errors.add(t);
                }
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals(1, results.stream().filter(r -> r).count());
        assertEquals(RunStatus.CANCELLED, e.analyses().find(id).orElseThrow().status());
        assertEquals(1, history.forAnalysis(id).stream().filter(ev -> "CANCELLED".equals(ev.toStatus())).count());
    }

    static void aCancelledRunCannotBeStartedAndARunningRunCannotBeCancelled(Env e) {
        long a = pending(e, "d1");
        assertTrue(e.analyses().cancel(a, "by test"));
        boolean started;
        try {
            e.analyses().markRunning(a);
            started = true;
        } catch (IllegalTransitionException ex) {
            started = false;
        }
        assertFalse(started, "CANCELLED is final");
        assertEquals(RunStatus.CANCELLED, e.analyses().find(a).orElseThrow().status());

        long b = pending(e, "d2");
        e.analyses().markRunning(b);
        assertFalse(e.analyses().cancel(b, "by test"), "a running analysis is not cancelled by the store either");
        assertEquals(RunStatus.RUNNING, e.analyses().find(b).orElseThrow().status());

        long run = e.executions().enqueue(new NewExecutionRun(b, "acme/shop", 3, "b".repeat(40), false, ExecutionStatus.QUEUED,
                null, List.of("shop.ATest#one()"))).run().id();
        assertTrue(e.executions().cancel(run, "by test"));
        assertFalse(e.executions().markRunning(run), "a cancelled execution is never started");
        assertEquals(ExecutionStatus.CANCELLED, e.executions().find(run).orElseThrow().status());
    }

    static void aRunningExecutionIsNotCancelled(Env e) {
        long a = pending(e, "d1");
        long run = e.executions().enqueue(new NewExecutionRun(a, "acme/shop", 3, "b".repeat(40), false, ExecutionStatus.QUEUED,
                null, List.of("shop.ATest#one()"))).run().id();
        assertTrue(e.executions().markRunning(run));
        assertFalse(e.executions().cancel(run, "by test"));
        assertEquals(ExecutionStatus.RUNNING, e.executions().find(run).orElseThrow().status());
    }
}
