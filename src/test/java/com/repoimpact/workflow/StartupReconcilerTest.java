package com.repoimpact.workflow;

import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.pr.PrCommentService;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.workflow.StartupReconciler.Report;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests of the reconciler's own bookkeeping; the end-to-end behaviour is in ReconciliationWorkflowTest. */
class StartupReconcilerTest {

    private static final String B = "b".repeat(40);

    private InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore executions = new InMemoryTestExecutionStore();
    private final List<String> log = new ArrayList<>();
    private final CommentFakes.Manual commentQueue = new CommentFakes.Manual();
    private PipelineCoordinator.ExecutionRequester requester = (id, optional) -> new Requested(Start.STARTED, null, "");

    private StartupReconciler reconciler(WorkflowSettings settings, StartupReconciler.Comments comments) {
        CommentScheduler scheduler = new CommentScheduler(new CommentFakes.FakePublisher(), settings.autoComment(), commentQueue, log::add);
        PipelineCoordinator coordinator = new PipelineCoordinator(settings, runs, tia, executions,
                (id, o) -> requester.requestAutomatic(id, o), scheduler, log::add);
        return new StartupReconciler(settings, runs, executions, coordinator, scheduler, comments,
                StartupReconciler.Limits.defaults(), Clock.systemUTC(), log::add);
    }

    private static StartupReconciler.Comments noComments() {
        return new StartupReconciler.Comments() {
            @Override
            public boolean enabled() {
                return false;
            }

            @Override
            public PrCommentService.GapReport gap(long analysisId) {
                throw new AssertionError("comments are off: nothing may be examined");
            }
        };
    }

    private long ready(int pr) {
        long id = runs.accept(new RunRequest("d" + pr, WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", pr, "a".repeat(40), B)).runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        tia.complete(id, B, new TestImpactReport(List.of(), List.of(), List.of(),
                new TestImpactSummary(0, 0, 0, 0, 0, 0, 0, 0, Map.of(), Map.of(), 0, 0, 0), List.of()));
        return id;
    }

    @Test
    void aFailingRequesterIsCountedAndDoesNotStopThePass() {
        ready(1);
        ready(2);
        requester = (id, o) -> {
            throw new IllegalStateException("secret-token-123");
        };
        Report r = reconciler(new WorkflowSettings(true, false, false), noComments()).reconcile();
        assertEquals(2, r.requestFailures());
        assertEquals(0, r.executionsRequested());
        assertTrue(log.stream().noneMatch(m -> m.contains("secret-token-123")));
    }

    @Test
    void theRunnersAnswersAreCountedSeparately() {
        long a = ready(1);
        long b = ready(2);
        long c = ready(3);
        requester = (id, o) -> new Requested(id == a ? Start.STARTED : id == b ? Start.RECORDED : Start.NOT_READY, null, "");
        Report r = reconciler(new WorkflowSettings(true, false, false), noComments()).reconcile();
        assertEquals(1, r.executionsRequested());
        assertEquals(1, r.declinesRecorded());
        assertEquals(1, r.notReady());
        assertEquals(3, r.examined());
    }

    @Test
    void withNoSwitchOnTheStoresAreNotEvenRead() {
        runs = new InMemoryAnalysisStore() {
            @Override
            public synchronized List<RunRecord> recent(String repository, int limit) {
                throw new AssertionError("nothing may be read while every switch is off");
            }
        };
        assertEquals(new Report(false, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                reconciler(WorkflowSettings.OFF, noComments()).reconcile());
        assertEquals(new Report(false, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                reconciler(new WorkflowSettings(false, false, true), noComments()).reconcile());
    }

    @Test
    void commentsThatAreNotEnabledAreNeverExamined() {
        ready(1);
        Report r = reconciler(new WorkflowSettings(false, true, false), noComments()).reconcile();
        assertEquals(0, r.commentsScheduled());
    }

    @Test
    void aStoreFailureInsideAPassIsLoggedByStartInAndNeverThrown() {
        runs = new InMemoryAnalysisStore() {
            @Override
            public synchronized List<RunRecord> recent(String repository, int limit) {
                throw new IllegalStateException("db down secret-token-123");
            }
        };
        StartupReconciler r = reconciler(new WorkflowSettings(true, false, false), noComments());
        r.startIn(Runnable::run);
        assertEquals(1, log.size());
        assertTrue(log.get(0).contains("failed (IllegalStateException)"));
        assertFalse(log.get(0).contains("secret-token-123"));
        assertThrows(IllegalStateException.class, r::reconcile, "reconcile itself reports the failure to its caller");
        Report ok = reconcilerAfterRecovery();
        assertFalse(ok.skipped(), "the failed pass released its lock");
    }

    private Report reconcilerAfterRecovery() {
        runs = new InMemoryAnalysisStore();
        return reconciler(new WorkflowSettings(true, false, false), noComments()).reconcile();
    }

    @Test
    void limitsAreValidatedAndClamped() {
        assertThrows(IllegalArgumentException.class, () -> new StartupReconciler.Limits(Duration.ofHours(-1), 1, 1));
        StartupReconciler.Limits l = new StartupReconciler.Limits(Duration.ZERO, 0, 0);
        assertEquals(1, l.maxItems());
        assertEquals(1, l.maxCommentAttempts());
        assertEquals(Duration.ofHours(24), StartupReconciler.Limits.defaults().lookback());
        assertEquals(3, StartupReconciler.Limits.defaults().maxCommentAttempts());
    }
}
