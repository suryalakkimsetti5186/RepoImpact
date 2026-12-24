package com.repoimpact.workflow;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.workflow.PipelineCoordinator.Outcome;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The coordinator's decisions, with a fake requester: it asks, or does not ask; it never decides eligibility itself. */
class PipelineCoordinatorTest {

    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);

    final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    final List<Long> requests = new ArrayList<>();
    final List<String> log = new ArrayList<>();
    final CommentFakes.Manual commentQueue = new CommentFakes.Manual();
    final CommentFakes.FakePublisher publisher = new CommentFakes.FakePublisher();
    BiFunction<Long, Boolean, Requested> answer = (id, optional) -> new Requested(Start.STARTED, null, "queued");

    private PipelineCoordinator coordinator(WorkflowSettings settings) {
        CommentScheduler comments = new CommentScheduler(publisher, settings.autoComment(), commentQueue, log::add);
        return new PipelineCoordinator(settings, runs, tia, executions, (id, optional) -> {
            requests.add(id);
            return answer.apply(id, optional);
        }, comments, log::add);
    }

    private static CommitImpact impact() {
        return new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());
    }

    private static TestImpactReport report() {
        return new TestImpactReport(List.of(), List.of(), List.of(),
                new TestImpactSummary(0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), 0, 0, 0), List.of());
    }

    private long completed(String delivery, WebhookEvent.Kind kind, Integer pr) {
        long id = runs.accept(new RunRequest(delivery, kind, "acme/shop", "feature", pr, BASE, HEAD)).runId();
        runs.markRunning(id);
        runs.complete(id, impact());
        return id;
    }

    private long ready(String delivery) {
        long id = completed(delivery, WebhookEvent.Kind.PULL_REQUEST, 3);
        tia.complete(id, HEAD, report());
        return id;
    }

    private TestExecutionRun row(long analysis, ExecutionStatus status, String reason) {
        return executions.enqueue(new NewExecutionRun(analysis, "acme/shop", 3, HEAD, false, status, reason, List.of("t"))).run();
    }

    // ------------------------------------------------------------------ flags

    @Test
    void withAutoRunOffNothingIsRequestedEvenWhenPushExecutionIsOn() {
        long id = ready("d1");
        assertEquals(Outcome.AUTO_RUN_DISABLED, coordinator(new WorkflowSettings(false, false, true)).afterImpact(id));
        assertTrue(requests.isEmpty(), "run-tests-on-push alone starts nothing");
        assertTrue(commentQueue.tasks.isEmpty());
    }

    @Test
    void withAutoRunOnAReadyPullRequestIsRequestedOnce() {
        long id = ready("d1");
        assertEquals(Outcome.REQUESTED, coordinator(new WorkflowSettings(true, false, false)).afterImpact(id));
        assertEquals(List.of(id), requests);
    }

    @Test
    void theOptionalTestsAreNeverIncludedAutomatically() {
        long id = ready("d1");
        boolean[] optional = {true};
        answer = (i, o) -> {
            optional[0] = o;
            return new Requested(Start.STARTED, null, "");
        };
        coordinator(new WorkflowSettings(true, false, false)).afterImpact(id);
        assertEquals(false, optional[0]);
    }

    @Test
    void aPushIsAskedForLikeAPullRequestSoTheRunnerCanStoreItsDecision() {
        long id = completed("p1", WebhookEvent.Kind.PUSH, null);
        tia.complete(id, HEAD, report());
        answer = (i, o) -> new Requested(Start.RECORDED, null, "PUSH_EXECUTION_DISABLED");
        assertEquals(Outcome.DECLINE_RECORDED, coordinator(new WorkflowSettings(true, false, false)).afterImpact(id));
        assertEquals(List.of(id), requests);
    }

    // ------------------------------------------------------------------ comments

    @Test
    void withAutoRunOffAFinishedAnalysisIsCommentedWhenAutoCommentIsOn() {
        long id = ready("d1");
        assertEquals(Outcome.AUTO_RUN_DISABLED, coordinator(new WorkflowSettings(false, true, false)).afterImpact(id));
        assertEquals(1, commentQueue.tasks.size());
        commentQueue.runAll();
        assertEquals(List.of(id), publisher.published);
    }

    @Test
    void aQueuedReportIsScheduledRightAfterTheRunWasQueued() {
        long id = ready("d1");
        coordinator(new WorkflowSettings(true, true, false)).afterImpact(id);
        assertEquals(1, commentQueue.tasks.size());
    }

    @Test
    void withAutoCommentOffNoCommentIsEverScheduled() {
        long id = ready("d1");
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, false, false));
        c.afterImpact(id);
        c.executionFinished(row(id, ExecutionStatus.COMPLETED, null));
        assertTrue(commentQueue.tasks.isEmpty());
        assertTrue(publisher.published.isEmpty());
    }

    @Test
    void aFinishedExecutionSchedulesTheFinalComment() {
        long id = ready("d1");
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, true, false));
        c.executionFinished(row(id, ExecutionStatus.COMPLETED, null));
        commentQueue.runAll();
        assertEquals(List.of(id), publisher.published);
    }

    @Test
    void failedInterruptedAndDeclinedRunsAreReportedToo() {
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, true, false));
        long a = ready("d1");
        c.executionFinished(row(a, ExecutionStatus.FAILED, "x"));
        long b = ready("d2");
        c.executionFinished(row(b, ExecutionStatus.INTERRUPTED, "x"));
        long d = ready("d3");
        c.executionFinished(row(d, ExecutionStatus.NOT_EXECUTED, "QUEUE_FULL: x"));
        commentQueue.runAll();
        assertEquals(List.of(a, b, d), publisher.published);
    }

    @Test
    void pushesAreNeverCommented() {
        long id = completed("p1", WebhookEvent.Kind.PUSH, null);
        tia.complete(id, HEAD, report());
        PipelineCoordinator c = coordinator(new WorkflowSettings(false, true, false));
        c.afterImpact(id);
        c.executionFinished(executions.enqueue(new NewExecutionRun(id, "acme/shop", null, HEAD, false,
                ExecutionStatus.COMPLETED, null, List.of("t"))).run());
        assertTrue(commentQueue.tasks.isEmpty());
    }

    @Test
    void aFullCommentQueueNeverBreaksTheCoordinator() {
        long id = ready("d1");
        commentQueue.full = true;
        assertEquals(Outcome.REQUESTED, coordinator(new WorkflowSettings(true, true, false)).afterImpact(id));
    }

    // ------------------------------------------------------------------ not ready

    @Test
    void anAnalysisThatIsNotCompletedIsNotReady() {
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, true, false));
        long pending = runs.accept(new RunRequest("a", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 3, BASE, HEAD)).runId();
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(pending));
        runs.markRunning(pending);
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(pending));
        runs.fail(pending, "boom");
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(pending));
        long interrupted = runs.accept(new RunRequest("b", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 4, BASE, HEAD)).runId();
        runs.markRunning(interrupted);
        runs.interruptRunningBefore(java.time.Instant.now().plusSeconds(5), "INTERRUPTED");
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(interrupted));
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(999));
        assertTrue(requests.isEmpty());
        assertTrue(commentQueue.tasks.isEmpty());
    }

    @Test
    void missingRunningFailedInterruptedOrStaleTestImpactIsNotReady() {
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, true, false));
        long none = completed("d1", WebhookEvent.Kind.PULL_REQUEST, 3);
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(none));
        long running = completed("d2", WebhookEvent.Kind.PULL_REQUEST, 4);
        tia.markRunning(running, HEAD);
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(running));
        long failed = completed("d3", WebhookEvent.Kind.PULL_REQUEST, 5);
        tia.fail(failed, HEAD, "boom");
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(failed));
        long interrupted = completed("d4", WebhookEvent.Kind.PULL_REQUEST, 6);
        tia.markRunning(interrupted, HEAD);
        tia.interruptRunningBefore(java.time.Instant.now().plusSeconds(5), "INTERRUPTED");
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(interrupted));
        long stale = completed("d5", WebhookEvent.Kind.PULL_REQUEST, 7);
        tia.complete(stale, "c".repeat(40), report());
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(stale));
        assertTrue(requests.isEmpty(), "no request without a complete test impact result for the analysed commit");
        assertTrue(commentQueue.tasks.isEmpty(), "no comment for an incomplete or unavailable result");
    }

    // ------------------------------------------------------------------ duplicates and failures

    @Test
    void anyStoredExecutionMeansAttemptedAndIsNeverRequestedAgain() {
        for (ExecutionStatus status : new ExecutionStatus[]{ExecutionStatus.COMPLETED, ExecutionStatus.FAILED,
                ExecutionStatus.TIMED_OUT, ExecutionStatus.BUILD_FAILED, ExecutionStatus.INTERRUPTED,
                ExecutionStatus.NOT_EXECUTED, ExecutionStatus.QUEUED}) {
            long id = ready("d-" + status);
            row(id, status, status == ExecutionStatus.NOT_EXECUTED ? "QUEUE_FULL: x" : null);
            assertEquals(Outcome.ALREADY_ATTEMPTED, coordinator(new WorkflowSettings(true, false, false)).afterImpact(id), status.name());
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void aSecondCallWhileTheFirstIsStillRequestingDoesNothing() {
        long id = ready("d1");
        PipelineCoordinator[] self = new PipelineCoordinator[1];
        Outcome[] inner = new Outcome[1];
        answer = (i, o) -> {
            inner[0] = self[0].afterImpact(id);
            return new Requested(Start.STARTED, null, "");
        };
        self[0] = coordinator(new WorkflowSettings(true, false, false));
        assertEquals(Outcome.REQUESTED, self[0].afterImpact(id));
        assertEquals(Outcome.REQUEST_IN_PROGRESS, inner[0]);
        assertEquals(1, requests.size());
    }

    @Test
    void aFailingRequestIsContainedStoresNothingAndMayBeRetried() {
        long id = ready("d1");
        answer = (i, o) -> {
            throw new IllegalStateException("secret-token-123");
        };
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, false, false));
        assertEquals(Outcome.REQUEST_FAILED, c.afterImpact(id)); // returns instead of throwing
        assertTrue(log.get(0).contains("IllegalStateException"));
        assertTrue(!log.get(0).contains("secret-token-123"));
        answer = (i, o) -> new Requested(Start.STARTED, null, "");
        assertEquals(Outcome.REQUESTED, c.afterImpact(id), "nothing was attempted, so a later call may ask again");
    }

    @Test
    void theRunnersAnswersAreMappedWithoutGuessing() {
        PipelineCoordinator c = coordinator(new WorkflowSettings(true, false, false));
        Map<Start, Outcome> expected = Map.of(Start.EXISTING, Outcome.ALREADY_ACTIVE, Start.RECORDED, Outcome.DECLINE_RECORDED,
                Start.NOT_READY, Outcome.NOT_REQUESTED, Start.BUSY, Outcome.NOT_REQUESTED, Start.NOT_FOUND, Outcome.NOT_REQUESTED);
        int n = 0;
        for (var e : expected.entrySet()) {
            long id = ready("d" + n++);
            answer = (i, o) -> new Requested(e.getKey(), null, "");
            assertEquals(e.getValue(), c.afterImpact(id), e.getKey().name());
        }
    }

    @Test
    void aFailingCommentSchedulingAfterAnExecutionNeverThrows() {
        long id = ready("d1");
        CommentScheduler broken = new CommentScheduler(new CommentFakes.FakePublisher() {
            @Override
            public boolean enabled() {
                throw new IllegalStateException("boom");
            }
        }, true, commentQueue, log::add);
        PipelineCoordinator c = new PipelineCoordinator(new WorkflowSettings(true, true, false), runs, tia, executions,
                (i, o) -> new Requested(Start.STARTED, null, ""), broken, log::add);
        assertDoesNotThrow(() -> c.executionFinished(row(id, ExecutionStatus.COMPLETED, null)));
        assertTrue(log.get(0).contains("IllegalStateException"));
    }
}
