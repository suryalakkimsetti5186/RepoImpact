package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.time.Clock;
import java.util.List;
import java.util.function.Function;

import static com.repoimpact.store.PendingRunsContract.Hand;
import static com.repoimpact.store.PendingRunsContract.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 7.5a: the lifecycle rules, cancellation and the recorded history, for every store implementation. The factory
 * receives the clock the stores must use.
 */
final class LifecycleContract {

    record Env(AnalysisStore analyses, TestExecutionStore executions, WorkflowHistory history) {
    }

    private LifecycleContract() {
    }

    private static List<String> statuses(List<WorkflowEvent> events) {
        return events.stream().map(e -> (e.fromStatus() == null ? "-" : e.fromStatus()) + ">" + e.toStatus()).toList();
    }

    private static long run(Env e, String delivery) {
        return e.analyses().accept(StoreContract.pullRequest(delivery)).runId();
    }

    // ---------------------------------------------------------------------------------------------- analyses

    static void aCancelledRunCannotBeCompletedFailedStartedOrRequeued(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long id = run(e, "d1");
        assertTrue(e.analyses().cancel(id, "not needed"));

        assertThrows(IllegalTransitionException.class, () -> e.analyses().complete(id, StoreContract.sampleImpact()));
        assertThrows(IllegalTransitionException.class, () -> e.analyses().fail(id, "boom"));
        assertThrows(IllegalTransitionException.class, () -> e.analyses().markRunning(id));
        assertFalse(e.analyses().requeue(id), "a cancelled run is final");

        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.CANCELLED, r.status());
        assertTrue(e.analyses().report(id).orElseThrow().changedMethods().isEmpty(), "no report was stored");
    }

    static void cancelOnlyAppliesToPendingRuns(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long running = run(e, "r");
        e.analyses().markRunning(running);
        long done = run(e, "c");
        e.analyses().complete(done, StoreContract.sampleImpact());
        long failed = run(e, "f");
        e.analyses().fail(failed, "boom");

        assertFalse(e.analyses().cancel(running, "x"));
        assertFalse(e.analyses().cancel(done, "x"));
        assertFalse(e.analyses().cancel(failed, "x"));
        assertFalse(e.analyses().cancel(9999, "x"), "an unknown run is not an error");
        assertEquals(RunStatus.RUNNING, e.analyses().find(running).orElseThrow().status());
        assertEquals(RunStatus.COMPLETED, e.analyses().find(done).orElseThrow().status());
        assertEquals(RunStatus.FAILED, e.analyses().find(failed).orElseThrow().status());
    }

    static void cancellingKeepsTheReasonAndTheTime(Function<Clock, Env> f) {
        Hand clock = new Hand();
        Env e = f.apply(clock);
        long id = run(e, "d1");
        clock.now = T0.plusSeconds(30);
        assertTrue(e.analyses().cancel(id, "operator said so"));
        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals("CANCELLED: operator said so", r.error());
        assertEquals(T0.plusSeconds(30), r.finishedAt());
        assertNull(r.startedAt());

        long other = run(e, "d2");
        assertTrue(e.analyses().cancel(other, null));
        assertEquals("CANCELLED: cancelled by an operator", e.analyses().find(other).orElseThrow().error());
    }

    static void aRunThatRecoveryInterruptedCannotBeCompletedLate(Function<Clock, Env> f) {
        Hand clock = new Hand();
        Env e = f.apply(clock);
        long id = run(e, "d1");
        e.analyses().markRunning(id);
        clock.now = T0.plusSeconds(600);
        assertEquals(List.of(id), e.analyses().interruptRunningBefore(T0.plusSeconds(300), "INTERRUPTED: test"));

        assertThrows(IllegalTransitionException.class, () -> e.analyses().complete(id, StoreContract.sampleImpact()));
        assertThrows(IllegalTransitionException.class, () -> e.analyses().fail(id, "late"));
        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.INTERRUPTED, r.status());
        assertEquals("INTERRUPTED: test", r.error());
        assertTrue(e.analyses().report(id).orElseThrow().changedMethods().isEmpty());
    }

    static void aRefusedChangeLeavesTheReportTheStatusAndTheHistoryUntouched(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long id = run(e, "d1");
        e.analyses().complete(id, StoreContract.sampleImpact());
        int before = e.history().forRun(WorkflowKind.ANALYSIS, id).size();

        IllegalTransitionException x = assertThrows(IllegalTransitionException.class, () -> e.analyses().fail(id, "boom"));
        assertEquals(WorkflowKind.ANALYSIS, x.kind());
        assertEquals(id, x.runId());
        assertEquals("COMPLETED", x.from());
        assertEquals("FAILED", x.to());

        RunRecord r = e.analyses().find(id).orElseThrow();
        assertEquals(RunStatus.COMPLETED, r.status());
        assertNull(r.error());
        assertEquals(3, e.analyses().report(id).orElseThrow().changedMethods().size());
        assertEquals(before, e.history().forRun(WorkflowKind.ANALYSIS, id).size(), "a refused change is not recorded");
    }

    static void changingAnUnknownRunIsReportedNotIgnored(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        assertThrows(IllegalArgumentException.class, () -> e.analyses().markRunning(4242));
        assertThrows(IllegalArgumentException.class, () -> e.analyses().fail(4242, "x"));
        assertThrows(IllegalArgumentException.class, () -> e.analyses().complete(4242, StoreContract.sampleImpact()));
    }

    static void everyAnalysisChangeIsRecordedInOrderWithItsTime(Function<Clock, Env> f) {
        Hand clock = new Hand();
        Env e = f.apply(clock);
        long id = run(e, "d1");
        clock.now = T0.plusSeconds(1);
        e.analyses().markRunning(id);
        clock.now = T0.plusSeconds(2);
        e.analyses().fail(id, "git exploded");
        clock.now = T0.plusSeconds(3);
        assertTrue(e.analyses().requeue(id));
        clock.now = T0.plusSeconds(4);
        e.analyses().markRunning(id);
        clock.now = T0.plusSeconds(5);
        e.analyses().complete(id, StoreContract.sampleImpact());

        List<WorkflowEvent> events = e.history().forRun(WorkflowKind.ANALYSIS, id);
        assertEquals(List.of("-" + ">PENDING", "PENDING>RUNNING", "RUNNING>FAILED", "FAILED>PENDING", "PENDING>RUNNING",
                "RUNNING>COMPLETED"), statuses(events));
        assertEquals("git exploded", events.get(2).reason());
        assertEquals("requeued", events.get(3).reason());
        assertEquals(T0.plusSeconds(2), events.get(2).at());
        assertEquals(T0.plusSeconds(5), events.get(5).at());
        for (WorkflowEvent ev : events) {
            assertEquals(id, ev.runId());
            assertEquals(id, ev.analysisId());
            assertEquals(WorkflowKind.ANALYSIS, ev.kind());
        }
        for (int i = 1; i < events.size(); i++) {
            assertTrue(events.get(i).id() > events.get(i - 1).id(), "oldest first");
        }
    }

    static void interruptionAndCancellationAreRecorded(Function<Clock, Env> f) {
        Hand clock = new Hand();
        Env e = f.apply(clock);
        long stuck = run(e, "d1");
        e.analyses().markRunning(stuck);
        long cancelled = run(e, "d2");
        clock.now = T0.plusSeconds(100);
        e.analyses().interruptRunningBefore(T0.plusSeconds(50), "INTERRUPTED: boot");
        e.analyses().cancel(cancelled, "not wanted");

        assertEquals(List.of("-" + ">PENDING", "PENDING>RUNNING", "RUNNING>INTERRUPTED"),
                statuses(e.history().forRun(WorkflowKind.ANALYSIS, stuck)));
        assertEquals("INTERRUPTED: boot", e.history().forRun(WorkflowKind.ANALYSIS, stuck).get(2).reason());
        assertEquals(List.of("-" + ">PENDING", "PENDING>CANCELLED"),
                statuses(e.history().forRun(WorkflowKind.ANALYSIS, cancelled)));
        assertEquals("CANCELLED: not wanted", e.history().forRun(WorkflowKind.ANALYSIS, cancelled).get(1).reason());
    }

    static void reasonsAreRedactedAndBoundedInTheHistory(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long id = run(e, "d1");
        String token = "ghp_" + "A1b2C3d4E5f6G7h8I9j0";
        e.analyses().fail(id, "clone failed with " + token + " " + "x".repeat(5000));

        WorkflowEvent failed = e.history().forRun(WorkflowKind.ANALYSIS, id).get(1);
        assertFalse(failed.reason().contains(token), "the token must not reach the history");
        assertTrue(failed.reason().contains("[REDACTED]"));
        assertTrue(failed.reason().length() <= 1000);
    }

    static void theHistoryOfOneAnalysisDoesNotIncludeAnother(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long a = run(e, "d1");
        long b = run(e, "d2");
        e.analyses().markRunning(a);
        assertEquals(2, e.history().forAnalysis(a).size());
        assertEquals(1, e.history().forAnalysis(b).size());
        assertTrue(e.history().forAnalysis(9999).isEmpty());
    }

    // ------------------------------------------------------------------------------------------- executions

    private static long queuedExecution(Env e, long analysis) {
        return e.executions().enqueue(TestExecutionStoreContract.queued(analysis)).run().id();
    }

    static void aQueuedExecutionCanBeCancelledAndIsThenFinal(Function<Clock, Env> f) {
        Hand clock = new Hand();
        Env e = f.apply(clock);
        long analysis = run(e, "d1");
        long id = queuedExecution(e, analysis);
        clock.now = T0.plusSeconds(7);

        assertTrue(e.executions().cancel(id, "wrong branch"));

        TestExecutionRun r = e.executions().find(id).orElseThrow();
        assertEquals(ExecutionStatus.CANCELLED, r.status());
        assertEquals("CANCELLED: wrong branch", r.reason());
        assertEquals(T0.plusSeconds(7), r.finishedAt());
        assertNull(r.startedAt());
        assertFalse(e.executions().markRunning(id), "a cancelled run never starts");
        assertFalse(e.executions().finish(id, TestExecutionStoreContract.completed(), List.of()),
                "and never receives results");
        assertFalse(e.executions().cancel(id, "again"), "cancelling twice is a no-op");
        assertEquals(ExecutionStatus.CANCELLED, e.executions().find(id).orElseThrow().status());
        assertEquals(List.of("-" + ">QUEUED", "QUEUED>CANCELLED"),
                statuses(e.history().forRun(WorkflowKind.EXECUTION, id)));
    }

    static void anExecutionThatStartedOrFinishedCannotBeCancelled(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long analysis = run(e, "d1");
        long running = queuedExecution(e, analysis);
        assertTrue(e.executions().markRunning(running));
        assertFalse(e.executions().cancel(running, "x"), "a running container is not stopped here");
        assertEquals(ExecutionStatus.RUNNING, e.executions().find(running).orElseThrow().status());

        assertTrue(e.executions().finish(running, TestExecutionStoreContract.completed(), List.of()));
        assertFalse(e.executions().cancel(running, "x"));
        assertEquals(ExecutionStatus.COMPLETED, e.executions().find(running).orElseThrow().status());
        assertFalse(e.executions().cancel(31337, "x"), "an unknown run is not an error");
    }

    static void everyExecutionChangeIsRecordedIncludingSupersession(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long analysis = run(e, "d1");
        long first = queuedExecution(e, analysis);
        e.executions().markRunning(first);
        e.executions().finish(first, TestExecutionStoreContract.completed(), List.of());
        long second = queuedExecution(e, analysis); // supersedes the finished first run

        assertEquals(List.of("-" + ">QUEUED", "QUEUED>RUNNING", "RUNNING>COMPLETED", "COMPLETED>SUPERSEDED"),
                statuses(e.history().forRun(WorkflowKind.EXECUTION, first)));
        assertEquals(List.of("-" + ">QUEUED"), statuses(e.history().forRun(WorkflowKind.EXECUTION, second)));
        assertEquals(analysis, e.history().forRun(WorkflowKind.EXECUTION, first).get(0).analysisId());
        assertEquals("replaced by a newer execution run", e.history().forRun(WorkflowKind.EXECUTION, first).get(3).reason());
    }

    static void aDeclinedExecutionIsRecordedAsCreatedInItsFinalStatus(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long analysis = run(e, "d1");
        long id = e.executions().enqueue(new NewExecutionRun(analysis, "acme/shop", 3, "b".repeat(40), false,
                ExecutionStatus.NOT_EXECUTED, "QUEUE_FULL: busy", List.of("shop.ATest#one()"))).run().id();

        List<WorkflowEvent> events = e.history().forRun(WorkflowKind.EXECUTION, id);
        assertEquals(List.of("-" + ">NOT_EXECUTED"), statuses(events));
        assertEquals("QUEUE_FULL: busy", events.get(0).reason());
    }

    static void interruptingActiveExecutionsIsRecordedPerRunAndSkipsFinishedOnes(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long a1 = run(e, "d1");
        long a2 = run(e, "d2");
        long a3 = run(e, "d3");
        long queued = queuedExecution(e, a1);
        long running = queuedExecution(e, a2);
        e.executions().markRunning(running);
        long done = queuedExecution(e, a3);
        e.executions().markRunning(done);
        e.executions().finish(done, TestExecutionStoreContract.completed(), List.of());

        assertEquals(2, e.executions().interruptActive("INTERRUPTED: boot"));

        assertEquals(List.of("-" + ">QUEUED", "QUEUED>INTERRUPTED"), statuses(e.history().forRun(WorkflowKind.EXECUTION, queued)));
        assertEquals(List.of("-" + ">QUEUED", "QUEUED>RUNNING", "RUNNING>INTERRUPTED"),
                statuses(e.history().forRun(WorkflowKind.EXECUTION, running)));
        assertEquals(List.of("-" + ">QUEUED", "QUEUED>RUNNING", "RUNNING>COMPLETED"),
                statuses(e.history().forRun(WorkflowKind.EXECUTION, done)));
        assertEquals("INTERRUPTED: boot", e.history().forRun(WorkflowKind.EXECUTION, running).get(2).reason());
    }

    static void theAnalysisHistoryHoldsEveryKindOfRunInOrder(Function<Clock, Env> f) {
        Env e = f.apply(new Hand());
        long analysis = run(e, "d1");
        e.analyses().markRunning(analysis);
        e.analyses().complete(analysis, StoreContract.sampleImpact());
        long exec = queuedExecution(e, analysis);
        e.executions().markRunning(exec);

        List<WorkflowEvent> all = e.history().forAnalysis(analysis);
        assertEquals(List.of(WorkflowKind.ANALYSIS, WorkflowKind.ANALYSIS, WorkflowKind.ANALYSIS, WorkflowKind.EXECUTION,
                WorkflowKind.EXECUTION), all.stream().map(WorkflowEvent::kind).toList());
        assertNotNull(all.get(3).at());
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i).id() > all.get(i - 1).id());
        }
    }
}
