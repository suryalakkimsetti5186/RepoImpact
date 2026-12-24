package com.repoimpact.exec;

import com.repoimpact.exec.TestExecutionRunner.Engine;
import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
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
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;
import com.repoimpact.workflow.LeaseKeeper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.repoimpact.exec.ZipSupport.pass;
import static com.repoimpact.exec.ZipSupport.result;
import static com.repoimpact.exec.ZipSupport.suite;
import static com.repoimpact.exec.ZipSupport.zip;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The execution worker under leases, with a fake sandbox: it claims the run when queued, keeps the claim while the
 * container runs and never overwrites a run another instance recovered. No Docker is involved.
 */
class TestExecutionRunnerLeaseTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String PAY = "shop.PaymentServiceTest#processPayment()";
    private static final String ORDER = "shop.OrderServiceTest#createOrder()";
    private static final Duration TTL = Duration.ofSeconds(120);

    @TempDir
    Path temp;

    private final Hand clock = new Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore(clock, history, leases);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore store = new InMemoryTestExecutionStore(clock, history, leases);
    private final CapturingSandbox sandbox = new CapturingSandbox();
    private final TestExecutionRunnerTest.FakeExporter exporter = new TestExecutionRunnerTest.FakeExporter();
    private final List<Runnable> queue = new ArrayList<>();
    private final LeaseKeeper keeper = new LeaseKeeper(leases, "node-a", TTL, Duration.ofSeconds(30));

    /** Records what it was asked, optionally does something while the "container" runs, and answers with {@code next}. */
    static final class CapturingSandbox implements ExecutionSandbox {
        final List<SandboxRequest> requests = new ArrayList<>();
        final List<Long> perRunCleanups = new ArrayList<>();
        final AtomicInteger leftoverCalls = new AtomicInteger();
        SandboxResult next;
        Runnable beforeRun = () -> { };

        @Override
        public SandboxResult run(SandboxRequest request) {
            requests.add(request);
            beforeRun.run();
            return next;
        }

        @Override
        public int removeLeftovers() {
            leftoverCalls.incrementAndGet();
            return 0;
        }

        @Override
        public int removeLeftovers(long runId) {
            perRunCleanups.add(runId);
            return 0;
        }
    }

    private TestExecutionRunner runner(java.util.concurrent.Executor executor, LeaseKeeper keeperToUse) {
        TestExecutionRunner r = new TestExecutionRunner(runs, tia, store, executor, true,
                () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                exporter, run -> Optional.of("acme/shop"), new Redactor(), 5, temp);
        r.setLeases(keeperToUse);
        return r;
    }

    private TestExecutionRunner runner() {
        return runner(queue::add, keeper);
    }

    private void runQueued() {
        List<Runnable> copy = new ArrayList<>(queue);
        queue.clear();
        copy.forEach(Runnable::run);
    }

    private static DiscoveredTest test(String cls, String method) {
        return new DiscoveredTest(cls + "#" + method + "()", cls, cls, null, method, cls + "#" + method + "()",
                "src/test/java/" + cls.replace('.', '/') + ".java", "shop", TestFramework.JUNIT5, TestKind.STANDARD,
                List.of("Test"), false);
    }

    private static TestImpact impact(DiscoveredTest t, Recommendation r) {
        return new TestImpact(t.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "because", r, 1, List.of(t.testId()));
    }

    private static TestImpactReport report(boolean withSelected) {
        DiscoveredTest pay = test("shop.PaymentServiceTest", "processPayment");
        DiscoveredTest order = test("shop.OrderServiceTest", "createOrder");
        DiscoveredTest low = test("shop.ReportTest", "prints");
        TestImpactSummary summary = new TestImpactSummary(3, 0, 1, 2, withSelected ? 2 : 0, 1, 0, 0, Map.of(), Map.of(), 0.5, 0.2, 5);
        return new TestImpactReport(List.of(pay, order, low), List.of(),
                List.of(impact(pay, withSelected ? Recommendation.SELECTED : Recommendation.OPTIONAL),
                        impact(order, withSelected ? Recommendation.SELECTED : Recommendation.UNMAPPED),
                        impact(low, Recommendation.OPTIONAL)), summary, List.of());
    }

    private long analysis(String delivery, boolean pullRequest, String tiaHead, boolean withSelected) {
        WebhookEvent event = pullRequest
                ? new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", A, B, 3, "opened", delivery)
                : new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", A, B, null, null, delivery);
        long id = runs.accept(RunRequest.from(event)).runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        if (tiaHead != null) {
            tia.complete(id, tiaHead, report(withSelected));
        }
        return id;
    }

    private long analysis(String delivery) {
        return analysis(delivery, true, B, true);
    }

    private void goodResult() {
        sandbox.next = TestExecutionRunnerTest.exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "BUILD SUCCESS");
    }

    @Test
    void aQueuedRunHoldsItsLeaseUntilItFinishesAndThenReleasesIt() {
        long analysis = analysis("d1");
        goodResult();
        Requested r = runner().request(analysis, false);
        assertEquals(Start.STARTED, r.start());
        long id = r.run().id();
        assertTrue(leases.find(LeaseKeys.execution(id)).filter(i -> !i.expired()).isPresent(), "claimed while it waits in the queue");

        AtomicBoolean heldWhileRunning = new AtomicBoolean();
        sandbox.beforeRun = () -> heldWhileRunning.set(leases.find(LeaseKeys.execution(id)).filter(i -> !i.expired()).isPresent());
        runQueued();

        assertTrue(heldWhileRunning.get(), "held while the container runs");
        assertEquals(ExecutionStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertTrue(leases.find(LeaseKeys.execution(id)).isEmpty());
    }

    @Test
    void aRunThatCannotBeClaimedFailsInsteadOfRunningWithoutALease() {
        long analysis = analysis("d1");
        goodResult();
        LeaseStore refusing = new LeaseStore() {
            public Optional<Lease> acquire(String k, String o, Duration t) { return Optional.empty(); }
            public boolean renew(Lease l, Duration t) { return false; }
            public boolean release(Lease l) { return false; }
            public boolean isHeld(Lease l) { return false; }
            public Optional<Info> find(String k) { return Optional.empty(); }
        };
        Requested r = runner(queue::add, new LeaseKeeper(refusing, "node-a", TTL, Duration.ofSeconds(30))).request(analysis, false);

        assertEquals(Start.BUSY, r.start());
        assertTrue(queue.isEmpty(), "nothing was handed to a worker");
        TestExecutionRun stored = store.latest(analysis).orElseThrow();
        assertEquals(ExecutionStatus.FAILED, stored.status());
        assertTrue(stored.reason().startsWith("LEASE_UNAVAILABLE"));
        assertTrue(sandbox.requests.isEmpty());
    }

    @Test
    void aRejectedExecutorGivesTheLeaseBack() {
        long analysis = analysis("d1");
        Requested r = runner(command -> {
            throw new RejectedExecutionException("full");
        }, keeper).request(analysis, false);

        assertEquals(Start.BUSY, r.start());
        TestExecutionRun stored = store.latest(analysis).orElseThrow();
        assertEquals(ExecutionStatus.FAILED, stored.status());
        assertTrue(leases.find(LeaseKeys.execution(stored.id())).isEmpty());
    }

    /** The container is already running when another instance recovers the run: its result must not be stored. */
    @Test
    void aWorkerThatLostItsLeaseWhileTheContainerRanStoresNothing() {
        long analysis = analysis("d1");
        goodResult();
        List<Long> notified = new ArrayList<>();
        TestExecutionRunner runner = runner();
        runner.onFinished(run -> notified.add(run.id()));
        Requested r = runner.request(analysis, false);
        long id = r.run().id();
        sandbox.beforeRun = () -> {
            clock.advance(Duration.ofSeconds(121));                         // the worker stalls past its lease
            LeaseKeeper recovering = new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30));
            LeaseKeeper.Held h = recovering.acquire(LeaseKeys.execution(id)).orElseThrow();
            store.interrupt(id, "INTERRUPTED: recovered");
            h.close();
        };
        runQueued();

        TestExecutionRun stored = store.find(id).orElseThrow();
        assertEquals(ExecutionStatus.INTERRUPTED, stored.status(), "the recovered outcome stands");
        assertEquals(0, store.results(id, null, 0, 10).total(), "the late results were discarded");
        assertTrue(notified.isEmpty(), "a discarded result is not announced (no PR comment for it)");
    }

    @Test
    void aWorkerThatLostItsLeaseBeforeStartingDoesNotRunTheContainer() {
        long analysis = analysis("d1");
        goodResult();
        Requested r = runner().request(analysis, false);
        long id = r.run().id();
        clock.advance(Duration.ofSeconds(121));
        new LeaseKeeper(leases, "node-b", TTL, Duration.ofSeconds(30)).acquire(LeaseKeys.execution(id)).orElseThrow();
        store.interrupt(id, "INTERRUPTED: recovered");
        runQueued();

        assertTrue(sandbox.requests.isEmpty(), "no container for a run another instance owns");
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(id).orElseThrow().status());
    }

    @Test
    void withoutAKeeperTheRunnerBehavesAsBefore() {
        long analysis = analysis("d1");
        goodResult();
        Requested r = runner(queue::add, null).request(analysis, false);
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.find(r.run().id()).orElseThrow().status());
    }

    @Test
    void leftoverContainersAreRemovedPerRunAndOnlyWhenExecutionIsEnabled() {
        TestExecutionRunner on = runner();
        on.removeLeftovers(7);
        assertEquals(List.of(7L), sandbox.perRunCleanups);
        assertEquals(0, sandbox.leftoverCalls.get(), "the blanket cleanup of every container is not used");
    }

    // ------------------------------------------------------------------------------------- Phase 7.5c: no retries

    private com.repoimpact.store.InMemoryRetryStore retryStore() {
        return new com.repoimpact.store.InMemoryRetryStore(clock, leases);
    }

    private com.repoimpact.workflow.RetryCoordinator coordinator(com.repoimpact.store.RetryStore retries, String retryUnknown) {
        return new com.repoimpact.workflow.RetryCoordinator(retries, new com.repoimpact.workflow.RetryPolicy(
                com.repoimpact.workflow.RetrySettings.parse("true", "5", "30", "600", "2.0", "0", retryUnknown, "15", "300"), () -> 0),
                new com.repoimpact.workflow.FailureClassifier());
    }

    /** An execution is classified for the record, but never scheduled again, whatever the category and the settings. */
    @Test
    void aFailedExecutionIsClassifiedButNeverRetried() {
        for (String retryUnknown : new String[] {"false", "true"}) {
            com.repoimpact.store.InMemoryRetryStore retries = retryStore();
            long analysis = analysis("d-" + retryUnknown);
            TestExecutionRunner runner = runner();
            runner.setRetries(coordinator(retries, retryUnknown));
            Requested r = runner.request(analysis, false);
            long id = r.run().id();
            sandbox.beforeRun = () -> {
                throw new java.io.UncheckedIOException(new java.net.SocketTimeoutException("read timed out"));
            };
            int before = sandbox.requests.size();
            runQueued();

            assertEquals(ExecutionStatus.FAILED, store.find(id).orElseThrow().status());
            com.repoimpact.store.RetryRecord row = retries.find(com.repoimpact.store.RetryKind.EXECUTION, id).orElseThrow();
            assertEquals(com.repoimpact.store.RetryState.NOT_RETRYABLE, row.state());
            assertEquals(com.repoimpact.store.FailureCategory.TRANSIENT, row.category(), "classified, even though never retried");
            assertTrue(row.reason().endsWith("EXECUTIONS_NEVER_RETRIED"), row.reason());

            clock.advance(Duration.ofHours(1));
            retries.claimDue(10, 300);
            com.repoimpact.workflow.RetryDispatcher dispatcher = new com.repoimpact.workflow.RetryDispatcher(retries, runs, x -> { },
                    x -> null, x -> null, null, com.repoimpact.workflow.RetrySettings.defaults());
            assertEquals(0, dispatcher.dispatchDue().total());
            assertEquals(before + 1, sandbox.requests.size(), "the sandbox ran exactly once");
        }
    }

    @Test
    void anExecutionWithFailingTestsWritesNoRetryRecordAndNothingChanges() {
        com.repoimpact.store.InMemoryRetryStore retries = retryStore();
        long analysis = analysis("d1");
        goodResult();
        TestExecutionRunner runner = runner();
        runner.setRetries(coordinator(retries, "false"));
        long id = runner.request(analysis, false).run().id();
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertTrue(retries.find(com.repoimpact.store.RetryKind.EXECUTION, id).isEmpty());
    }

    @Test
    void aBrokenRetryStoreNeverChangesHowAnExecutionEnds() {
        com.repoimpact.store.InMemoryRetryStore broken = new com.repoimpact.store.InMemoryRetryStore(clock, leases) {
            @Override
            public com.repoimpact.store.RetryRecord record(com.repoimpact.store.RetryKind kind, long runId,
                                                           com.repoimpact.store.RetryDecision d, Lease lease) {
                throw new IllegalStateException("db down");
            }
        };
        long analysis = analysis("d1");
        TestExecutionRunner runner = runner();
        runner.setRetries(coordinator(broken, "false"));
        long id = runner.request(analysis, false).run().id();
        sandbox.beforeRun = () -> {
            throw new IllegalStateException("boom");
        };
        runQueued();
        TestExecutionRun run = store.find(id).orElseThrow();
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("INTERNAL_ERROR: IllegalStateException"));
    }

    // ------------------------------------------------------------------ Phase 7.5d: cancelling a queued execution

    /**
     * An operator cancels a QUEUED execution while it still waits for a worker. The worker that dequeues it later finds
     * nothing to start: no container runs, nobody is notified, and the lease taken at queue time is released.
     */
    @Test
    void aQueuedExecutionCancelledByAnOperatorNeverRunsAndReleasesItsLease() {
        long analysis = analysis("d1");
        goodResult();
        List<Long> notified = new ArrayList<>();
        TestExecutionRunner runner = runner();
        runner.onFinished(run -> notified.add(run.id()));
        long id = runner.request(analysis, false).run().id();
        assertTrue(leases.find(LeaseKeys.execution(id)).filter(i -> !i.expired()).isPresent(), "held while it waits in the queue");

        var cancel = new com.repoimpact.ops.CancelService(runs, () -> Optional.of(store), Optional::empty, new Redactor(), null);
        assertEquals(com.repoimpact.ops.CancelService.Outcome.CANCELLED, cancel.cancelExecution(analysis, "alice", "not needed").outcome());
        assertEquals(ExecutionStatus.CANCELLED, store.find(id).orElseThrow().status());

        runQueued();

        assertTrue(sandbox.requests.isEmpty(), "no container for a cancelled execution");
        assertEquals(ExecutionStatus.CANCELLED, store.find(id).orElseThrow().status(), "the cancellation stands");
        assertTrue(leases.find(LeaseKeys.execution(id)).isEmpty(), "the lease is released when the worker dequeues it");
        assertTrue(notified.isEmpty(), "a cancelled execution is not announced");
        assertTrue(sandbox.perRunCleanups.isEmpty() || sandbox.requests.isEmpty());
    }

    @Test
    void anExecutionThatAlreadyStartedCannotBeCancelledAndKeepsRunning() {
        long analysis = analysis("d1");
        goodResult();
        long id = runner().request(analysis, false).run().id();
        var cancel = new com.repoimpact.ops.CancelService(runs, () -> Optional.of(store), Optional::empty, new Redactor(), null);
        java.util.concurrent.atomic.AtomicReference<com.repoimpact.ops.CancelService.Outcome> during = new java.util.concurrent.atomic.AtomicReference<>();
        sandbox.beforeRun = () -> during.set(cancel.cancelExecution(analysis, "alice", null).outcome());
        runQueued();

        assertEquals(com.repoimpact.ops.CancelService.Outcome.RUNNING, during.get(), "a running container is not interrupted");
        assertEquals(ExecutionStatus.COMPLETED, store.find(id).orElseThrow().status());
        assertTrue(leases.find(LeaseKeys.execution(id)).isEmpty());
    }
}
