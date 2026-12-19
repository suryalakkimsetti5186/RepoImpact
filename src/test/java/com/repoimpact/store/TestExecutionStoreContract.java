package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.TestOutcome;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Behaviour every {@link TestExecutionStore} must have; run against each implementation. */
final class TestExecutionStoreContract {

    static final String HEAD = "b".repeat(40);
    static final List<String> TESTS = List.of("shop.ATest#one()", "shop.ATest#two()", "shop.BTest#three()");

    private TestExecutionStoreContract() {
    }

    static NewExecutionRun queued(long analysisId) {
        return new NewExecutionRun(analysisId, "acme/shop", 3, HEAD, false, ExecutionStatus.QUEUED, null, TESTS);
    }

    static ExecutionFinish completed() {
        return new ExecutionFinish(ExecutionStatus.COMPLETED, "ok", "MAVEN", 3, 2, 1, 1, 0, 0, 1, 4200, "build log",
                "a note");
    }

    static List<TestExecutionResult> sampleResults() {
        return List.of(new TestExecutionResult(TESTS.get(0), TestOutcome.PASSED, 100, null, null, null),
                new TestExecutionResult(TESTS.get(1), TestOutcome.FAILED, 250, "AssertionFailedError", "expected 1",
                        "line 1\nline 2"),
                new TestExecutionResult(TESTS.get(2), TestOutcome.NOT_RUN, 0, null, null, null));
    }

    static void queuedRunRoundTripsThroughItsLifecycle(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-1");
        EnqueueResult e = store.enqueue(queued(analysis));
        assertTrue(e.created());
        TestExecutionRun q = e.run();
        assertEquals(ExecutionStatus.QUEUED, q.status());
        assertEquals(analysis, q.analysisId());
        assertEquals("acme/shop", q.repository());
        assertEquals(Integer.valueOf(3), q.prNumber());
        assertEquals(HEAD, q.headSha());
        assertEquals(TESTS, q.selectedTestIds());
        assertEquals(3, q.selected());
        assertNotNull(q.queuedAt());
        assertNull(q.startedAt());
        assertNull(q.finishedAt());

        assertTrue(store.markRunning(q.id()));
        assertFalse(store.markRunning(q.id()), "a run is never started twice");
        TestExecutionRun running = store.find(q.id()).orElseThrow();
        assertEquals(ExecutionStatus.RUNNING, running.status());
        assertNotNull(running.startedAt());

        assertTrue(store.finish(q.id(), completed(), sampleResults()));
        TestExecutionRun done = store.find(q.id()).orElseThrow();
        assertEquals(ExecutionStatus.COMPLETED, done.status());
        assertEquals("ok", done.reason());
        assertEquals("MAVEN", done.buildTool());
        assertEquals(3, done.selected());
        assertEquals(2, done.executed());
        assertEquals(1, done.passed());
        assertEquals(1, done.failed());
        assertEquals(0, done.errors());
        assertEquals(0, done.skipped());
        assertEquals(1, done.notRun());
        assertEquals(Long.valueOf(4200), done.durationMillis());
        assertEquals("build log", done.log());
        assertEquals("a note", done.error());
        assertNotNull(done.finishedAt());
        assertEquals(TESTS, done.selectedTestIds());
        assertEquals(q.id(), store.latest(analysis).orElseThrow().id());
    }

    static void anActiveRunIsReturnedInsteadOfCreatingAnother(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-2");
        EnqueueResult first = store.enqueue(queued(analysis));
        EnqueueResult again = store.enqueue(queued(analysis));
        assertTrue(first.created());
        assertFalse(again.created());
        assertEquals(first.run().id(), again.run().id());
        store.markRunning(first.run().id());
        EnqueueResult whileRunning = store.enqueue(queued(analysis));
        assertFalse(whileRunning.created());
        assertEquals(ExecutionStatus.RUNNING, whileRunning.run().status());
    }

    static void aRerunSupersedesEarlierRunsButKeepsTheirResults(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-3");
        long first = store.enqueue(queued(analysis)).run().id();
        store.markRunning(first);
        store.finish(first, completed(), sampleResults());

        EnqueueResult second = store.enqueue(queued(analysis));
        assertTrue(second.created());
        assertTrue(second.run().id() != first);
        assertEquals(ExecutionStatus.SUPERSEDED, store.find(first).orElseThrow().status());
        assertEquals(second.run().id(), store.latest(analysis).orElseThrow().id());
        assertEquals(3, store.results(first, null, 0, 10).total(), "results of a superseded run stay readable");

        store.markRunning(second.run().id());
        store.finish(second.run().id(), new ExecutionFinish(ExecutionStatus.BUILD_FAILED, "BUILD", "MAVEN", 3, 0, 0, 0, 0, 0,
                3, 10, null, null), List.of());
        EnqueueResult third = store.enqueue(queued(analysis));
        assertTrue(third.created());
        assertEquals(ExecutionStatus.SUPERSEDED, store.find(second.run().id()).orElseThrow().status());
    }

    static void aFinalStatusIsNeverOverwritten(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-4");
        long id = store.enqueue(queued(analysis)).run().id();
        store.markRunning(id);
        assertTrue(store.finish(id, completed(), sampleResults()));
        assertFalse(store.finish(id, new ExecutionFinish(ExecutionStatus.FAILED, "late", null, 3, 0, 0, 0, 0, 0, 3, 1,
                null, null), List.of()));
        assertFalse(store.markRunning(id));
        TestExecutionRun run = store.find(id).orElseThrow();
        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(3, store.results(id, null, 0, 10).total());
    }

    static void aRunCanFinishStraightFromQueued(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-5");
        long id = store.enqueue(queued(analysis)).run().id();
        assertTrue(store.finish(id, ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "REJECTED", null, 3, 0, null, null),
                List.of()));
        assertEquals(ExecutionStatus.FAILED, store.find(id).orElseThrow().status());
        assertTrue(store.enqueue(queued(analysis)).created(), "a finished run does not block a new one");
    }

    static void aRunDecidedWithoutExecutionIsStoredAsFinished(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-6");
        EnqueueResult e = store.enqueue(new NewExecutionRun(analysis, "acme/shop", 3, HEAD, false,
                ExecutionStatus.NOT_EXECUTED, "EXECUTION_DISABLED: off", TESTS));
        assertTrue(e.created());
        TestExecutionRun run = e.run();
        assertEquals(ExecutionStatus.NOT_EXECUTED, run.status());
        assertEquals("EXECUTION_DISABLED: off", run.reason());
        assertNotNull(run.finishedAt());
        assertEquals(3, run.selected());
        assertEquals(3, run.notRun());
        assertEquals(0, run.executed());
        EnqueueResult next = store.enqueue(queued(analysis));
        assertTrue(next.created(), "a finished run does not block a new one");
        assertEquals(ExecutionStatus.SUPERSEDED, store.find(run.id()).orElseThrow().status());
    }

    static void resultsPageAndFilter(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-7");
        long id = store.enqueue(queued(analysis)).run().id();
        store.markRunning(id);
        List<TestExecutionResult> rows = new ArrayList<>();
        TestOutcome[] pattern = {TestOutcome.PASSED, TestOutcome.FAILED, TestOutcome.PASSED, TestOutcome.ERROR,
                TestOutcome.PASSED, TestOutcome.SKIPPED, TestOutcome.FAILED};
        for (int i = 0; i < pattern.length; i++) {
            rows.add(new TestExecutionResult("shop.T#t" + i + "()", pattern[i], i, null, null, null));
        }
        store.finish(id, completed(), rows);

        ResultPage first = store.results(id, null, 0, 3);
        assertEquals(7, first.total());
        assertEquals(3, first.items().size());
        assertEquals("shop.T#t0()", first.items().get(0).testId());
        ResultPage last = store.results(id, null, 2, 3);
        assertEquals(1, last.items().size());
        assertEquals("shop.T#t6()", last.items().get(0).testId());
        assertEquals(0, store.results(id, null, 5, 3).items().size());

        ResultPage failed = store.results(id, TestOutcome.FAILED, 0, 10);
        assertEquals(2, failed.total());
        assertEquals(List.of("shop.T#t1()", "shop.T#t6()"), failed.items().stream().map(TestExecutionResult::testId).toList());
        assertEquals(0, store.results(id, TestOutcome.NOT_RUN, 0, 10).total());
    }

    static void failureDetailsRoundTrip(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-8");
        long id = store.enqueue(queued(analysis)).run().id();
        store.markRunning(id);
        store.finish(id, completed(), sampleResults());
        TestExecutionResult failed = store.results(id, TestOutcome.FAILED, 0, 10).items().get(0);
        assertEquals("AssertionFailedError", failed.failureType());
        assertEquals("expected 1", failed.failureMessage());
        assertEquals("line 1\nline 2", failed.failureExcerpt());
        assertEquals(250, failed.durationMillis());
        TestExecutionResult passed = store.results(id, TestOutcome.PASSED, 0, 10).items().get(0);
        assertNull(passed.failureType());
        assertNull(passed.failureMessage());
    }

    static void pushRunsHaveNoPullRequestNumber(AnalysisStore runs, TestExecutionStore store) {
        long analysis = TiaStoreContract.newRun(runs, "d-9");
        TestExecutionRun run = store.enqueue(new NewExecutionRun(analysis, "acme/shop", null, HEAD, true,
                ExecutionStatus.QUEUED, null, TESTS)).run();
        assertNull(run.prNumber());
        assertTrue(run.includeOptional());
        assertNull(store.find(run.id()).orElseThrow().prNumber());
    }

    static void interruptActiveMarksOnlyQueuedAndRunningRuns(AnalysisStore runs, TestExecutionStore store) {
        long a = TiaStoreContract.newRun(runs, "d-10");
        long b = TiaStoreContract.newRun(runs, "d-11");
        long c = TiaStoreContract.newRun(runs, "d-12");
        long queued = store.enqueue(queued(a)).run().id();
        long running = store.enqueue(queued(b)).run().id();
        store.markRunning(running);
        long done = store.enqueue(queued(c)).run().id();
        store.markRunning(done);
        store.finish(done, completed(), sampleResults());

        assertEquals(2, store.interruptActive("INTERRUPTED: restart"));
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(queued).orElseThrow().status());
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(running).orElseThrow().status());
        assertEquals("INTERRUPTED: restart", store.find(running).orElseThrow().reason());
        assertNotNull(store.find(running).orElseThrow().finishedAt());
        assertEquals(ExecutionStatus.COMPLETED, store.find(done).orElseThrow().status());
        assertEquals(0, store.interruptActive("again"));
        assertTrue(store.enqueue(queued(a)).created(), "an interrupted run does not block a new one");
    }

    static void runsBelongToTheirOwnAnalysis(AnalysisStore runs, TestExecutionStore store) {
        long a = TiaStoreContract.newRun(runs, "d-13");
        long b = TiaStoreContract.newRun(runs, "d-14");
        long runA = store.enqueue(queued(a)).run().id();
        assertTrue(store.enqueue(queued(b)).created(), "an active run of another analysis does not block this one");
        assertEquals(runA, store.latest(a).orElseThrow().id());
        assertEquals(ExecutionStatus.QUEUED, store.latest(a).orElseThrow().status());
    }

    static void concurrentRequestsCreateExactlyOneActiveRun(AnalysisStore runs, TestExecutionStore store) throws Exception {
        long analysis = TiaStoreContract.newRun(runs, "d-15");
        int threads = 4;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<EnqueueResult>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return store.enqueue(queued(analysis));
            }));
        }
        go.countDown();
        int created = 0;
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (java.util.concurrent.Future<EnqueueResult> f : futures) {
            EnqueueResult r = f.get(30, java.util.concurrent.TimeUnit.SECONDS);
            ids.add(r.run().id());
            if (r.created()) {
                created++;
            }
        }
        pool.shutdownNow();
        assertEquals(1, created);
        assertEquals(1, ids.size());
    }

    static void unknownIdsAreEmpty(TestExecutionStore store) {
        assertTrue(store.find(999).isEmpty());
        assertTrue(store.latest(999).isEmpty());
        assertFalse(store.markRunning(999));
        assertFalse(store.finish(999, completed(), List.of()));
        assertEquals(0, store.results(999, null, 0, 10).total());
        assertEquals(0, store.interruptActive("x"));
    }
}
