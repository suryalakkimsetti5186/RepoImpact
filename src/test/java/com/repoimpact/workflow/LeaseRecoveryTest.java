package com.repoimpact.workflow;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TiaStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lease-based recovery on the in-memory stores: only runs whose lease expired are interrupted. */
class LeaseRecoveryTest {

    private static final Duration TTL = Duration.ofSeconds(120);
    private static final Duration GRACE = Duration.ofSeconds(300);
    private static final String HEAD = "b".repeat(40);

    private final Hand clock = new Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock, history, leases);
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore(clock, history, leases);
    private final InMemoryTestImpactStore testImpact = new InMemoryTestImpactStore();
    private final List<Long> cleaned = new ArrayList<>();

    private LeaseKeeper keeper(String id) {
        return new LeaseKeeper(leases, id, TTL, Duration.ofSeconds(30));
    }

    private LeaseRecovery recovery(String instance) {
        return new LeaseRecovery(analyses, testImpact, executions, leases, keeper(instance), GRACE, clock, cleaned::add);
    }

    private long analysis(String delivery) {
        WebhookEvent event = new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", "a".repeat(40), HEAD, 3,
                "opened", delivery);
        return analyses.accept(RunRequest.from(event)).runId();
    }

    private long runningAnalysis(String delivery, LeaseKeeper worker) {
        long id = analysis(delivery);
        if (worker == null) {
            analyses.markRunning(id);
        } else {
            analyses.markRunning(id, worker.acquire(LeaseKeys.analysis(id)).orElseThrow().lease());
        }
        return id;
    }

    private long queuedExecution(String delivery, LeaseKeeper worker) {
        long analysis = analysis(delivery);
        analyses.complete(analysis, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        long id = executions.enqueue(new NewExecutionRun(analysis, "acme/shop", 3, HEAD, false, ExecutionStatus.QUEUED, null,
                List.of("shop.T#a()"))).run().id();
        if (worker != null) {
            worker.acquire(LeaseKeys.execution(id)).orElseThrow();
        }
        return id;
    }

    @Test
    void anAnalysisWhoseLeaseExpiredIsInterruptedAndTheLeaseIsFreedAgain() {
        long id = runningAnalysis("d1", keeper("dead"));
        clock.advance(Duration.ofSeconds(121));

        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(List.of(id), r.analyses());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
        assertEquals(LeaseRecovery.ANALYSIS_MESSAGE, analyses.find(id).orElseThrow().error());
        assertTrue(leases.find(LeaseKeys.analysis(id)).isEmpty(), "recovery gives its short lease back");
    }

    @Test
    void recoveryCountsWhatItInterruptsAndWhatItLeavesAlone() {
        com.repoimpact.metrics.MetricsRegistry metrics = new com.repoimpact.metrics.MetricsRegistry();
        long dead = runningAnalysis("d1", keeper("dead"));
        LeaseKeeper alive = keeper("node-a");
        runningAnalysis("d2", alive);
        clock.advance(Duration.ofSeconds(100));
        alive.renewAll();
        clock.advance(Duration.ofSeconds(21));
        LeaseRecovery recovery = recovery("node-b");
        recovery.setMetrics(metrics);

        recovery.recover();

        assertEquals(1, metrics.counter(com.repoimpact.metrics.Metrics.RECOVERY_OPERATIONS, "analysis", "interrupted"));
        assertEquals(1, metrics.counter(com.repoimpact.metrics.Metrics.RECOVERY_OPERATIONS, "any", "skipped_live_lease"));
        assertEquals(RunStatus.INTERRUPTED, analyses.find(dead).orElseThrow().status());
    }

    @Test
    void aRunWithALiveRenewedLeaseIsNeverInterrupted() {
        LeaseKeeper worker = keeper("node-a");
        long id = runningAnalysis("d1", worker);
        for (int i = 0; i < 4; i++) {
            clock.advance(Duration.ofSeconds(100));
            worker.renewAll();
        }
        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(0, r.total());
        assertEquals(1, r.skippedValid());
        assertEquals(RunStatus.RUNNING, analyses.find(id).orElseThrow().status());
    }

    @Test
    void aStartingInstanceLeavesRunsOfOtherLiveInstancesAlone() {
        LeaseKeeper other = keeper("node-a");
        long analysis = runningAnalysis("d1", other);
        long execution = queuedExecution("d2", other);
        executions.markRunning(execution, leases.find(LeaseKeys.execution(execution)).orElseThrow().lease());

        LeaseRecovery.Result r = recovery("node-b-restarted").recover();

        assertEquals(0, r.total());
        assertEquals(RunStatus.RUNNING, analyses.find(analysis).orElseThrow().status());
        assertEquals(ExecutionStatus.RUNNING, executions.find(execution).orElseThrow().status());
        assertTrue(cleaned.isEmpty(), "no container of a live run is touched");
    }

    @Test
    void aRunWithoutAnyLeaseIsInterruptedOnlyAfterTheOrphanGrace() {
        long id = runningAnalysis("legacy", null);
        clock.advance(Duration.ofSeconds(299));
        LeaseRecovery.Result young = recovery("node-b").recover();
        assertEquals(0, young.total());
        assertEquals(1, young.skippedYoung());
        assertEquals(RunStatus.RUNNING, analyses.find(id).orElseThrow().status());

        clock.advance(Duration.ofSeconds(2));
        assertEquals(List.of(id), recovery("node-b").recover().analyses());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void queuedAndRunningExecutionsWithExpiredLeasesAreInterruptedAndTheirContainersCleanedPerRun() {
        long queued = queuedExecution("q", keeper("dead"));
        long running = queuedExecution("r", keeper("dead"));
        executions.markRunning(running);
        clock.advance(Duration.ofSeconds(121));

        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(List.of(queued, running), r.executions().stream().sorted().toList());
        assertEquals(ExecutionStatus.INTERRUPTED, executions.find(queued).orElseThrow().status());
        assertEquals(ExecutionStatus.INTERRUPTED, executions.find(running).orElseThrow().status());
        assertEquals(LeaseRecovery.EXECUTION_MESSAGE, executions.find(running).orElseThrow().reason());
        assertEquals(List.of(queued, running), cleaned.stream().sorted().toList());
    }

    @Test
    void aQueuedExecutionOfALiveInstanceIsNotInterrupted() {
        LeaseKeeper worker = keeper("node-a");
        long queued = queuedExecution("q", worker);
        clock.advance(Duration.ofSeconds(100));
        worker.renewAll();
        clock.advance(Duration.ofSeconds(100));
        assertEquals(0, recovery("node-b").recover().total());
        assertEquals(ExecutionStatus.QUEUED, executions.find(queued).orElseThrow().status());
    }

    @Test
    void aTestImpactRunWithAnExpiredLeaseIsInterrupted() {
        long id = analysis("t");
        analyses.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        keeper("dead").acquire(LeaseKeys.testImpact(id)).orElseThrow();
        testImpact.markRunning(id, HEAD);
        clock.advance(Duration.ofSeconds(121));

        LeaseRecovery.Result r = recovery("node-b").recover();

        assertEquals(List.of(id), r.testImpact());
        assertEquals(TiaStatus.INTERRUPTED, testImpact.findRun(id).orElseThrow().status());
    }

    @Test
    void finishedRunsAreNeverTouched() {
        long done = runningAnalysis("done", keeper("dead"));
        analyses.complete(done, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        analysis("pending");
        clock.advance(Duration.ofDays(1));
        assertEquals(0, recovery("node-b").recover().total());
        assertEquals(RunStatus.COMPLETED, analyses.find(done).orElseThrow().status());
    }

    @Test
    void aStaleWorkerCannotCompleteARunRecoveryInterrupted() {
        LeaseKeeper dead = keeper("node-a");
        Lease stale = dead.acquire(LeaseKeys.analysis(1)).orElseThrow().lease();
        long id = analysis("d1");
        assertEquals(1, id);
        analyses.markRunning(id, stale);
        clock.advance(Duration.ofSeconds(121));
        recovery("node-b").recover();

        assertThrows(LeaseLostException.class,
                () -> analyses.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()), stale));
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void recoveringTwiceInterruptsOnce() {
        long id = runningAnalysis("d1", keeper("dead"));
        clock.advance(Duration.ofSeconds(121));
        assertEquals(List.of(id), recovery("node-b").recover().analyses());
        assertEquals(0, recovery("node-c").recover().total());
    }

    @Test
    void twoInstancesRecoveringAtTheSameTimeInterruptEachRunExactlyOnce() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            ids.add(runningAnalysis("d" + i, keeper("dead")));
        }
        clock.advance(Duration.ofSeconds(121));
        LeaseRecovery b = recovery("node-b");
        LeaseRecovery c = recovery("node-c");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<LeaseRecovery.Result>> results = new ArrayList<>();
            for (LeaseRecovery r : List.of(b, c)) {
                results.add(pool.submit(() -> {
                    go.await();
                    return r.recover();
                }));
            }
            go.countDown();
            int interrupted = 0;
            for (Future<LeaseRecovery.Result> f : results) {
                interrupted += f.get().analyses().size();
            }
            assertEquals(ids.size(), interrupted, "every run was interrupted by exactly one of the two instances");
        } finally {
            pool.shutdownNow();
        }
        for (long id : ids) {
            assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
            long events = history.forAnalysis(id).stream().filter(e -> "INTERRUPTED".equals(e.toStatus())).count();
            assertEquals(1, events);
        }
    }

    @Test
    void oneFailingRunDoesNotStopTheRecoveryOfTheOthers() {
        InMemoryAnalysisStore flaky = new InMemoryAnalysisStore(clock, history, leases) {
            @Override
            public boolean interrupt(long runId, String message) {
                if (runId == 1) {
                    throw new IllegalStateException("boom");
                }
                return super.interrupt(runId, message);
            }
        };
        LeaseKeeper dead = keeper("dead");
        for (int i = 1; i <= 2; i++) {
            long id = flaky.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", "a".repeat(40),
                    HEAD, i, "opened", "f" + i))).runId();
            flaky.markRunning(id, dead.acquire(LeaseKeys.analysis(id)).orElseThrow().lease());
        }
        clock.advance(Duration.ofSeconds(121));
        LeaseRecovery r = new LeaseRecovery(flaky, testImpact, executions, leases, keeper("node-b"), GRACE, clock, null);

        assertEquals(List.of(2L), r.recover().analyses());
        assertEquals(RunStatus.RUNNING, flaky.find(1).orElseThrow().status(), "left for the next pass");
        assertTrue(leases.find(LeaseKeys.analysis(1)).isEmpty(), "the short recovery lease was given back even though the interrupt failed");
    }

    @Test
    void aFailingCleanupDoesNotUndoTheInterruption() {
        long id = queuedExecution("q", keeper("dead"));
        clock.advance(Duration.ofSeconds(121));
        LeaseRecovery r = new LeaseRecovery(analyses, testImpact, executions, leases, keeper("node-b"), GRACE, clock, x -> {
            throw new IllegalStateException("docker not reachable");
        });
        assertEquals(List.of(id), r.recover().executions());
        assertEquals(ExecutionStatus.INTERRUPTED, executions.find(id).orElseThrow().status());
    }
}
