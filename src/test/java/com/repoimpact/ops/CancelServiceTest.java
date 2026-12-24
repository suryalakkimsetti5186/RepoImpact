package com.repoimpact.ops;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.ops.CancelService.Outcome;
import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.StoreFixtures;
import com.repoimpact.store.WorkflowEvent;
import com.repoimpact.workflow.FailureClassifier;
import com.repoimpact.workflow.RetryCoordinator;
import com.repoimpact.workflow.RetryPolicy;
import com.repoimpact.workflow.RetrySettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Cancellation rules: only PENDING analyses and QUEUED executions are cancelled; running work answers 409. */
class CancelServiceTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryWorkflowHistory history = new InMemoryWorkflowHistory();
    private final InMemoryAnalysisStore analyses = new InMemoryAnalysisStore(clock, history);
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore(clock, history);
    private final InMemoryRetryStore retryStore = new InMemoryRetryStore(clock, null);
    private final RetryCoordinator retries = new RetryCoordinator(retryStore,
            new RetryPolicy(RetrySettings.parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "86400")),
            new FailureClassifier());
    private final MetricsRegistry metrics = new MetricsRegistry();
    private final CancelService service = new CancelService(analyses, () -> Optional.of(executions),
            () -> Optional.of(retries), new Redactor(List.of("s3cr3t-token")), metrics);

    private long pending(String delivery) {
        return analyses.accept(StoreFixtures.pullRequest(delivery)).runId();
    }

    private long running(String delivery) {
        long id = pending(delivery);
        analyses.markRunning(id);
        return id;
    }

    private long failed(String delivery) {
        long id = running(delivery);
        analyses.fail(id, "boom", null);
        return id;
    }

    private static final List<String> TESTS = List.of("shop.ATest#one()");

    private long queuedExecution(long analysisId) {
        return executions.enqueue(new NewExecutionRun(analysisId, "acme/shop", 3, "b".repeat(40), false,
                ExecutionStatus.QUEUED, null, TESTS)).run().id();
    }

    private static RetryDecision scheduled() {
        return new RetryDecision(1, 3, FailureCategory.TRANSIENT, RetryState.SCHEDULED, 30, "NETWORK_TIMEOUT", "IOException");
    }

    private List<WorkflowEvent> cancelEvents(long analysis) {
        return history.forAnalysis(analysis).stream().filter(e -> "CANCELLED".equals(e.toStatus())).toList();
    }

    // ---------------------------------------------------------------- analysis

    @Test
    void aPendingAnalysisIsCancelledAndTheEventNamesTheActor() {
        long id = pending("d1");
        CancelService.Result r = service.cancelAnalysis(id, "alice", "wrong branch");
        assertEquals(Outcome.CANCELLED, r.outcome());
        assertEquals(200, r.outcome().http());
        assertEquals("CANCELLED", r.status());
        assertEquals(RunStatus.CANCELLED, analyses.find(id).orElseThrow().status());
        List<WorkflowEvent> events = cancelEvents(id);
        assertEquals(1, events.size());
        assertEquals("CANCELLED: by alice: wrong branch", events.get(0).reason());
        assertEquals("PENDING", events.get(0).fromStatus());
    }

    @Test
    void cancellingTwiceIsIdempotentAndWritesOneEvent() {
        long id = pending("d1");
        assertEquals(Outcome.CANCELLED, service.cancelAnalysis(id, "alice", null).outcome());
        CancelService.Result again = service.cancelAnalysis(id, "bob", null);
        assertEquals(Outcome.ALREADY_CANCELLED, again.outcome());
        assertEquals(200, again.outcome().http());
        assertEquals(1, cancelEvents(id).size());
    }

    @Test
    void aRunningAnalysisIsNeverCancelled() {
        long id = running("d1");
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.RUNNING, r.outcome());
        assertEquals(409, r.outcome().http());
        assertEquals(RunStatus.RUNNING, analyses.find(id).orElseThrow().status());
        assertTrue(cancelEvents(id).isEmpty());
    }

    @Test
    void aCompletedAnalysisCannotBeCancelled() {
        long id = running("d1");
        analyses.complete(id, StoreFixtures.sampleImpact());
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.NOT_CANCELLABLE, r.outcome());
        assertEquals(409, r.outcome().http());
        assertEquals(RunStatus.COMPLETED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void anUnknownAnalysisIs404() {
        CancelService.Result r = service.cancelAnalysis(999, "alice", null);
        assertEquals(Outcome.NOT_FOUND, r.outcome());
        assertEquals(404, r.outcome().http());
        assertNull(r.runId());
    }

    @Test
    void cancellingAFailedRunStopsItsRetryAndKeepsItFailed() {
        long id = failed("d1");
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.RETRY_CANCELLED, r.outcome());
        assertEquals("FAILED", r.status());
        assertEquals(RunStatus.FAILED, analyses.find(id).orElseThrow().status());
        assertEquals(RetryState.CANCELLED, retryStore.find(RetryKind.ANALYSIS, id).orElseThrow().state());
        assertTrue(cancelEvents(id).isEmpty(), "the run itself did not change");
    }

    @Test
    void aFailedRunWithoutAPendingRetryIs409AndSecondCancelIsToo() {
        long id = failed("d1");
        assertEquals(Outcome.NOT_CANCELLABLE, service.cancelAnalysis(id, "alice", null).outcome());
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        assertEquals(Outcome.RETRY_CANCELLED, service.cancelAnalysis(id, "alice", null).outcome());
        assertEquals(Outcome.NOT_CANCELLABLE, service.cancelAnalysis(id, "alice", null).outcome(), "duplicate request");
    }

    @Test
    void anInterruptedRunKeepsItsStatusToo() {
        long id = running("d1");
        analyses.interrupt(id, "restart");
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.RETRY_CANCELLED, r.outcome());
        assertEquals(RunStatus.INTERRUPTED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void aRetryClaimedByTheDispatcherButNotYetRequeuedIsStillStopped() {
        long id = failed("d1");
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        clock.advance(java.time.Duration.ofMinutes(10));
        assertEquals(1, retryStore.claimDue(5, 86400).size());
        assertEquals(RetryState.DISPATCHED, retryStore.find(RetryKind.ANALYSIS, id).orElseThrow().state());
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.RETRY_CANCELLED, r.outcome());
        assertEquals(RetryState.CANCELLED, retryStore.find(RetryKind.ANALYSIS, id).orElseThrow().state());
    }

    @Test
    void ifTheDispatcherAlreadyRequeuedTheRunItIsCancelledToo() {
        long id = failed("d1");
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        clock.advance(java.time.Duration.ofMinutes(10));
        retryStore.claimDue(5, 86400);
        assertTrue(analyses.requeue(id));           // FAILED -> PENDING, what the dispatcher does before starting it
        CancelService.Result r = service.cancelAnalysis(id, "alice", null);
        assertEquals(Outcome.CANCELLED, r.outcome());
        assertEquals(RunStatus.CANCELLED, analyses.find(id).orElseThrow().status());
    }

    @Test
    void cancellingAPendingRunAlsoCancelsAWaitingRetryOfIt() {
        long id = failed("d1");
        retryStore.record(RetryKind.ANALYSIS, id, scheduled(), null);
        assertTrue(analyses.requeue(id));
        assertEquals(Outcome.CANCELLED, service.cancelAnalysis(id, "alice", null).outcome());
        assertEquals(RetryState.CANCELLED, retryStore.find(RetryKind.ANALYSIS, id).orElseThrow().state());
    }

    // ---------------------------------------------------------------- execution

    @Test
    void aQueuedExecutionIsCancelled() {
        long analysis = pending("d1");
        long run = queuedExecution(analysis);
        CancelService.Result r = service.cancelExecution(analysis, "alice", "not needed");
        assertEquals(Outcome.CANCELLED, r.outcome());
        assertEquals(Long.valueOf(run), r.runId());
        assertEquals(ExecutionStatus.CANCELLED, executions.find(run).orElseThrow().status());
        assertEquals(Outcome.ALREADY_CANCELLED, service.cancelExecution(analysis, "alice", null).outcome());
    }

    @Test
    void aRunningExecutionIsNeverCancelled() {
        long analysis = pending("d1");
        long run = queuedExecution(analysis);
        assertTrue(executions.markRunning(run));
        CancelService.Result r = service.cancelExecution(analysis, "alice", null);
        assertEquals(Outcome.RUNNING, r.outcome());
        assertEquals(409, r.outcome().http());
        assertEquals(ExecutionStatus.RUNNING, executions.find(run).orElseThrow().status());
    }

    @Test
    void aFinishedExecutionIs409() {
        long analysis = pending("d1");
        long run = queuedExecution(analysis);
        executions.markRunning(run);
        executions.finish(run, com.repoimpact.store.ExecutionFinish.withoutResults(ExecutionStatus.FAILED, "x", null, 1, 0, null, null), List.of());
        CancelService.Result r = service.cancelExecution(analysis, "alice", null);
        assertEquals(Outcome.NOT_CANCELLABLE, r.outcome());
        assertEquals("FAILED", r.status());
    }

    @Test
    void executionNotFoundCases() {
        assertEquals(Outcome.NOT_FOUND, service.cancelExecution(404, "alice", null).outcome());
        long analysis = pending("d1");
        CancelService.Result none = service.cancelExecution(analysis, "alice", null);
        assertEquals(Outcome.NOT_FOUND, none.outcome());
        assertTrue(none.message().contains("No test execution"));
    }

    @Test
    void aCancelledExecutionIsNotStartedLater() {
        long analysis = pending("d1");
        long run = queuedExecution(analysis);
        service.cancelExecution(analysis, "alice", null);
        assertFalse(executions.markRunning(run), "a worker that dequeues it afterwards finds nothing to start");
        assertEquals(ExecutionStatus.CANCELLED, executions.find(run).orElseThrow().status());
    }

    // ---------------------------------------------------------------- races

    @Test
    void concurrentCancelsOfOneRunHaveExactlyOneWinner() throws Exception {
        long id = pending("d1");
        int n = 8;
        CountDownLatch go = new CountDownLatch(1);
        List<Outcome> outcomes = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            ts[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                outcomes.add(service.cancelAnalysis(id, "alice", null).outcome());
            });
            ts[i].start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join();
        }
        assertEquals(n, outcomes.size());
        assertEquals(1, outcomes.stream().filter(o -> o == Outcome.CANCELLED).count());
        assertEquals(n - 1, outcomes.stream().filter(o -> o == Outcome.ALREADY_CANCELLED).count());
        assertEquals(1, cancelEvents(id).size());
    }

    @Test
    void aCancelAndAWorkerStartRaceHasOneConsistentWinner() throws Exception {
        for (int round = 0; round < 200; round++) {
            long id = pending("race-" + round);
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger started = new AtomicInteger();
            List<Outcome> out = java.util.Collections.synchronizedList(new ArrayList<>());
            Thread worker = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    analyses.markRunning(id);
                    started.incrementAndGet();
                } catch (RuntimeException ignored) {
                    // an illegal transition is the other legal result of losing
                }
            });
            Thread canceller = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                out.add(service.cancelAnalysis(id, "alice", null).outcome());
            });
            worker.start();
            canceller.start();
            go.countDown();
            worker.join();
            canceller.join();
            RunStatus status = analyses.find(id).orElseThrow().status();
            if (out.get(0) == Outcome.CANCELLED) {
                assertEquals(0, started.get(), "a cancelled run must not have started");
                assertEquals(RunStatus.CANCELLED, status);
            } else {
                assertEquals(Outcome.RUNNING, out.get(0));
                assertEquals(1, started.get());
                assertEquals(RunStatus.RUNNING, status);
            }
        }
    }

    // ---------------------------------------------------------------- input handling, audit, metrics

    @Test
    void actorAndReasonAreSanitisedAndRedacted() {
        long id = pending("d1");
        service.cancelAnalysis(id, "al ice\n<script>", "token s3cr3t-token\nline2\u0007" + "x".repeat(400));
        String reason = cancelEvents(id).get(0).reason();
        assertTrue(reason.startsWith("CANCELLED: by alicescript: token [REDACTED] line2"), reason);
        assertFalse(reason.contains("s3cr3t-token"));
        assertFalse(reason.contains("\n"));
        assertTrue(reason.length() < 300);
        assertEquals("unknown", CancelService.actor(null));
        assertEquals("unknown", CancelService.actor("!!!"));
        assertEquals(60, CancelService.actor("a".repeat(100)).length());
    }

    @Test
    void everyRequestIsCountedByOutcome() {
        long id = pending("d1");
        service.cancelAnalysis(id, "alice", null);
        service.cancelAnalysis(id, "alice", null);
        service.cancelAnalysis(12345, "alice", null);
        long running = running("d2");
        service.cancelAnalysis(running, "alice", null);
        assertEquals(1, metrics.counter(Metrics.CANCEL_REQUESTS, "analysis", "cancelled"));
        assertEquals(1, metrics.counter(Metrics.CANCEL_REQUESTS, "analysis", "already_cancelled"));
        assertEquals(1, metrics.counter(Metrics.CANCEL_REQUESTS, "analysis", "not_found"));
        assertEquals(1, metrics.counter(Metrics.CANCEL_REQUESTS, "analysis", "running"));
    }

    @Test
    void worksWithoutRetriesOrExecutionStore() {
        CancelService bare = new CancelService(analyses, Optional::empty, Optional::empty, null, null);
        long id = pending("d1");
        assertEquals(Outcome.CANCELLED, bare.cancelAnalysis(id, "alice", null).outcome());
        assertEquals(Outcome.NOT_FOUND, bare.cancelExecution(id, "alice", null).outcome());
        long failed = failed("d2");
        assertEquals(Outcome.NOT_CANCELLABLE, bare.cancelAnalysis(failed, "alice", null).outcome());
    }

    @Test
    void aStoreFailureIsReportedWithoutDetails() {
        // an analysis store that throws: the message must be fixed text, not the exception message
        var failing = new InMemoryAnalysisStore(clock, history) {
            @Override
            public Optional<com.repoimpact.store.RunRecord> find(long runId) {
                throw new IllegalStateException("jdbc:mysql://secret-host/db password=hunter2");
            }
        };
        CancelService svc = new CancelService(failing, Optional::empty, Optional::empty, null, metrics);
        CancelService.Result r = svc.cancelAnalysis(1, "alice", null);
        assertEquals(409, r.outcome().http());
        assertEquals("The request could not be completed.", r.message());
        assertFalse(r.toMap().toString().contains("hunter2"));
        assertEquals(1, metrics.counter(Metrics.CANCEL_REQUESTS, "analysis", "error"));
    }
}
