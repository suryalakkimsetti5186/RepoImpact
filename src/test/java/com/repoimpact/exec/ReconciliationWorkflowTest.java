package com.repoimpact.exec;


import com.repoimpact.exec.TestExecutionRunner.Engine;
import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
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
import com.repoimpact.workflow.CommentScheduler;
import com.repoimpact.workflow.CommentFakes;
import com.repoimpact.workflow.PipelineCoordinator;
import com.repoimpact.workflow.PipelineCoordinator.Outcome;
import com.repoimpact.workflow.WorkflowSettings;
import com.repoimpact.workflow.StartupReconciler;
import com.repoimpact.workflow.StartupReconciler.Report;
import com.repoimpact.workflow.StaleRunRecovery;
import com.repoimpact.pr.*;
import com.repoimpact.github.*;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.TestExecutionRun;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunStatus;
import java.util.Set;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static com.repoimpact.exec.ZipSupport.pass;
import static com.repoimpact.exec.ZipSupport.result;
import static com.repoimpact.exec.ZipSupport.suite;
import static com.repoimpact.exec.ZipSupport.zip;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Milestone 7.4d end to end: real runner, real stores, real comment service and real coordinator, scheduler and
 * reconciler; only the sandbox and GitHub are fakes. Nothing here shows that Docker isolation or GitHub works.
 */
class ReconciliationWorkflowTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String C = "c".repeat(40);

    /** An in-memory stand-in for the comments of pull requests, with scripted failures. */
    static final class FakeApi implements PullRequestCommentApi {
        final List<RemoteComment> comments = new ArrayList<>();
        final List<String> calls = new ArrayList<>();
        GitHubApiException failNext;

        @Override
        public synchronized List<RemoteComment> listComments(String repository, int prNumber, Deadline d) throws GitHubApiException {
            calls.add("list");
            maybeFail();
            return new ArrayList<>(comments);
        }

        @Override
        public synchronized RemoteComment create(String repository, int prNumber, String body, Deadline d) throws GitHubApiException {
            calls.add("create");
            maybeFail();
            RemoteComment c = new RemoteComment(1000 + comments.size(), body, "https://example.test/c/" + comments.size());
            comments.add(c);
            return c;
        }

        @Override
        public synchronized RemoteComment update(String repository, long id, String body, Deadline d) throws GitHubApiException {
            calls.add("update");
            maybeFail();
            for (int i = 0; i < comments.size(); i++) {
                if (comments.get(i).id() == id) {
                    comments.set(i, new RemoteComment(id, body, comments.get(i).htmlUrl()));
                    return comments.get(i);
                }
            }
            throw new GitHubApiException(GitHubApiException.Kind.NOT_FOUND, "gone");
        }

        private void maybeFail() throws GitHubApiException {
            if (failNext != null) {
                GitHubApiException e = failNext;
                failNext = null;
                throw e;
            }
        }

        synchronized long count(String call) {
            return calls.stream().filter(call::equals).count();
        }
    }

    @TempDir
    Path temp;

    final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    final InMemoryTestExecutionStore store = new InMemoryTestExecutionStore();
    final InMemoryPrCommentStore commentStates = new InMemoryPrCommentStore();
    final FakeApi api = new FakeApi();
    final List<Runnable> queue = new ArrayList<>();
    final List<String> sandboxRuns = new ArrayList<>();
    final List<String> exports = new ArrayList<>();
    final List<String> log = new ArrayList<>();
    final CommentFakes.Manual commentQueue = new CommentFakes.Manual();
    /** "SAME" means the pull request's head lives in the analysed repository. */
    volatile Optional<String> headRepository = Optional.of("SAME");
    volatile Runnable inRequest = () -> {
    };
    boolean commentsEnabled = true;
    /** The clock the reconciler sees; a test moves it forward instead of depending on the speed of the machine. */
    Clock reconcilerClock = Clock.systemUTC();

    private TestExecutionRunner runner(boolean executionEnabled, int maxPending) {
        ExecutionSandbox sandbox = new ExecutionSandbox() {
            @Override
            public SandboxResult run(SandboxRequest request) {
                sandboxRuns.add(request.containerName());
                return new SandboxResult(SandboxResult.Kind.EXITED, 0,
                        zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), false, "", false, 5, null);
            }

            @Override
            public int removeLeftovers() {
                return 0;
            }
        };
        return new TestExecutionRunner(runs, tia, store, queue::add, executionEnabled,
                () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                (run, target) -> {
                    exports.add(run.headSha());
                    java.nio.file.Files.writeString(target.resolve("pom.xml"), "<project/>");
                }, run -> {
                    inRequest.run();
                    return headRepository.map(h -> "SAME".equals(h) ? run.repository() : h);
                }, new Redactor(), maxPending, temp);
    }

    /** One application "process": runner, comment service, coordinator, scheduler and reconciler wired as in WorkflowWiring. */
    final class App {
        final TestExecutionRunner runner;
        final PipelineCoordinator coordinator;
        final StartupReconciler reconciler;
        final PrCommentService comments;

        App(WorkflowSettings settings, boolean executionEnabled, int maxPending, StartupReconciler.Limits limits) {
            runner = runner(executionEnabled, maxPending);
            runner.supersededWhen(new AnalysisSupersession(runs));
            runner.automaticPushes(settings.runTestsOnPush());
            comments = new PrCommentService(runs, tia, store, commentStates, api, new PrCommentRenderer(), new Redactor(),
                    commentsEnabled, Duration.ofSeconds(20), Clock.systemUTC());
            CommentScheduler scheduler = new CommentScheduler(new CommentScheduler.Publisher() {
                @Override
                public boolean enabled() {
                    return comments.enabled();
                }

                @Override
                public PrCommentService.Result publish(long id) throws GitHubApiException {
                    return comments.publish(id);
                }
            }, settings.autoComment(), commentQueue, log::add);
            coordinator = new PipelineCoordinator(settings, runs, tia, store, runner::requestAutomatic, scheduler, log::add);
            runner.onFinished(coordinator::executionFinished);
            reconciler = new StartupReconciler(settings, runs, store, coordinator, scheduler,
                    StartupReconciler.Comments.of(comments), limits, reconcilerClock, log::add);
        }

        App(WorkflowSettings settings) {
            this(settings, true, 5, StartupReconciler.Limits.defaults());
        }
    }

    private void runQueued() {
        List<Runnable> copy = new ArrayList<>(queue);
        queue.clear();
        copy.forEach(Runnable::run);
    }

    private static DiscoveredTest test() {
        String id = "shop.PaymentServiceTest#processPayment()";
        return new DiscoveredTest(id, "shop.PaymentServiceTest", "shop.PaymentServiceTest", null, "processPayment", id,
                "src/test/java/shop/PaymentServiceTest.java", "shop", TestFramework.JUNIT5, TestKind.STANDARD, List.of("Test"), false);
    }

    private static TestImpactReport report() {
        DiscoveredTest t = test();
        TestImpactSummary summary = new TestImpactSummary(1, 0, 1, 1, 1, 0, 0, 0, Map.of(), Map.of(), 0.5, 0.2, 5);
        return new TestImpactReport(List.of(t), List.of(),
                List.of(new TestImpact(t.testId(), ImpactType.DIRECT, TestConfidence.HIGH, "because", Recommendation.SELECTED, 1,
                        List.of(t.testId()))), summary, List.of());
    }

    private static CommitImpact impact() {
        return new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of());
    }

    /** A completed analysis with a complete test impact result: the state right before an execution would be requested. */
    private long ready(String delivery, WebhookEvent.Kind kind, Integer pr, String head) {
        long id = runs.accept(new RunRequest(delivery, kind, "acme/shop", kind == WebhookEvent.Kind.PUSH ? "main" : "feature", pr, A, head))
                .runId();
        runs.markRunning(id);
        runs.complete(id, impact());
        tia.complete(id, head, report());
        return id;
    }

    private long readyPr(String delivery, int pr, String head) {
        return ready(delivery, WebhookEvent.Kind.PULL_REQUEST, pr, head);
    }

    private TestExecutionRun row(long analysis, ExecutionStatus status, String reason, String head) {
        return store.enqueue(new NewExecutionRun(analysis, "acme/shop", 3, head, false, status, reason, List.of("t"))).run();
    }

    private static final WorkflowSettings BOTH = new WorkflowSettings(true, true, false);
    private static final WorkflowSettings RUN_ONLY = new WorkflowSettings(true, false, false);
    private static final WorkflowSettings COMMENT_ONLY = new WorkflowSettings(false, true, false);

    // ------------------------------------------------------------------ 1 normal event to PR feedback

    @Test
    void aWebhookGoesThroughAnalysisExecutionAndCommentWithoutReconciliation() {
        App app = new App(BOTH);
        List<Long> analysed = new ArrayList<>();
        ImpactJob job = new ImpactJob(null, null) {
            @Override
            public void run(long runId, WebhookEvent event) {
                runs.markRunning(runId);
                runs.complete(runId, impact());
                tia.complete(runId, runs.find(runId).orElseThrow().headSha(), report());
                analysed.add(runId);
                app.coordinator.afterImpact(runId);
            }
        };
        WebhookService service = new WebhookService("s3cret", Set.of(), runs, job, Runnable::run, new InMemorySourceStore());
        byte[] body = SourcePayloads.sameRepoPr("opened", 3).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(WebhookResult.Outcome.ACCEPTED, service.handle("pull_request", "d1", WebhookSignature.sign("s3cret", body), body).outcome());
        assertEquals(1, analysed.size());
        long id = analysed.get(0);
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
        commentQueue.runAll();
        assertEquals(1, api.count("create") + api.count("update"));
        Report r = app.reconciler.reconcile();
        assertEquals(0, r.executionsRequested() + r.commentsScheduled(), "nothing was missing");
        assertEquals(1, sandboxRuns.size());
    }

    // ------------------------------------------------------------------ 2, 8 eligible execution and missing queued run

    @Test
    void aCompletedAnalysisWithoutAnyExecutionRowGetsItsRunAfterARestart() {
        long id = readyPr("d1", 3, B); // the process died between "test impact done" and "execution requested"
        App restarted = new App(RUN_ONLY);
        Report r = restarted.reconciler.reconcile();
        assertEquals(1, r.executionsRequested());
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
        assertEquals(1, sandboxRuns.size());
    }

    // ------------------------------------------------------------------ 3 fork

    @Test
    void aForkPullRequestIsNeverExecutedByReconciliationAndTheDeclineIsStored() {
        long id = readyPr("d1", 3, B);
        headRepository = Optional.of("mallory/shop");
        Report r = new App(RUN_ONLY).reconciler.reconcile();
        assertEquals(1, r.declinesRecorded());
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("FORK_PR_NOT_ALLOWED"));
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty(), "fork code is never exported");
    }

    @Test
    void anUnknownHeadRepositoryIsNeverExecutedByReconciliation() {
        long id = readyPr("d1", 3, B);
        headRepository = Optional.empty();
        new App(RUN_ONLY).reconciler.reconcile();
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"));
        assertTrue(exports.isEmpty());
    }

    // ------------------------------------------------------------------ 4 restart with pending runs

    @Test
    void aRestartRedispatchesPendingRunsMarksRunningOnesInterruptedAndThenReconciles() {
        long pending = runs.accept(new RunRequest("p", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 3, A, B)).runId();
        long running = runs.accept(new RunRequest("r", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 4, A, C)).runId();
        runs.markRunning(running);
        App app = new App(RUN_ONLY);
        Instant boot = Instant.now().plusSeconds(1);
        StaleRunRecovery.Result recovered = new StaleRunRecovery(runs, tia, boot).recover();
        assertEquals(List.of(running), recovered.analyses());
        ImpactJob job = new ImpactJob(null, null) {
            @Override
            public void run(long runId, WebhookEvent event) {
                runs.markRunning(runId);
                runs.complete(runId, impact());
                tia.complete(runId, runs.find(runId).orElseThrow().headSha(), report());
                app.coordinator.afterImpact(runId);
            }
        };
        int dispatched = new PendingRunDispatcher(runs, job, Runnable::run, boot).dispatchOrphans();
        assertEquals(1, dispatched);
        runQueued();
        assertEquals(RunStatus.COMPLETED, runs.find(pending).orElseThrow().status());
        assertEquals(ExecutionStatus.COMPLETED, store.latest(pending).orElseThrow().status());
        assertEquals(RunStatus.INTERRUPTED, runs.find(running).orElseThrow().status());
        assertTrue(store.latest(running).isEmpty(), "an interrupted analysis is not executed");
        Report r = app.reconciler.reconcile();
        assertEquals(0, r.executionsRequested());
        assertEquals(1, sandboxRuns.size());
    }

    // ------------------------------------------------------------------ 5, 6, 7 attempted work is never repeated

    @Test
    void everyKindOfStoredExecutionRowMeansAttemptedAndIsNeverRequestedAgain() {
        ExecutionStatus[] all = {ExecutionStatus.INTERRUPTED, ExecutionStatus.FAILED, ExecutionStatus.NOT_EXECUTED,
                ExecutionStatus.TIMED_OUT, ExecutionStatus.BUILD_FAILED, ExecutionStatus.COMPLETED, ExecutionStatus.QUEUED};
        int n = 0;
        for (ExecutionStatus status : all) {
            long id = readyPr("d-" + status, 10 + n++, B);
            row(id, status, status == ExecutionStatus.NOT_EXECUTED ? "QUEUE_FULL: x" : status.isActive() ? null : "REASON: x", B);
        }
        new App(RUN_ONLY).reconciler.reconcile();
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty());
        for (long id = 1; id <= all.length; id++) {
            assertEquals(all[(int) id - 1], store.latest(id).orElseThrow().status(), "row of analysis " + id + " unchanged");
        }
    }

    @Test
    void aRestartAfterAnInterruptedExecutionDoesNotRerunIt() {
        long id = readyPr("d1", 3, B);
        App first = new App(RUN_ONLY);
        first.coordinator.afterImpact(id);
        queue.clear(); // the process dies with the run queued
        App restarted = new App(RUN_ONLY);
        restarted.runner.recoverStale();
        assertEquals(ExecutionStatus.INTERRUPTED, store.latest(id).orElseThrow().status());
        Report r = restarted.reconciler.reconcile();
        runQueued();
        assertEquals(0, r.executionsRequested());
        assertTrue(sandboxRuns.isEmpty());
        assertEquals(ExecutionStatus.INTERRUPTED, store.latest(id).orElseThrow().status());
    }

    @Test
    void aFailedExecutionIsNotRerunAfterARestart() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.FAILED, "INTERNAL_ERROR: x", B);
        new App(RUN_ONLY).reconciler.reconcile();
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
    }

    @Test
    void aQueueFullDeclineStaysDeclinedEvenWhenThereIsRoomAfterTheRestart() {
        long a = readyPr("d1", 3, B);
        long b = readyPr("d2", 4, C);
        App app = new App(RUN_ONLY, true, 1, StartupReconciler.Limits.defaults());
        app.coordinator.afterImpact(a);
        app.coordinator.afterImpact(b);
        assertTrue(store.latest(b).orElseThrow().reason().startsWith("QUEUE_FULL"));
        runQueued();
        App restarted = new App(RUN_ONLY, true, 1, StartupReconciler.Limits.defaults());
        Report r = restarted.reconciler.reconcile();
        runQueued();
        assertEquals(0, r.executionsRequested());
        assertTrue(store.latest(b).orElseThrow().reason().startsWith("QUEUE_FULL"));
        assertEquals(1, sandboxRuns.size());
    }

    // ------------------------------------------------------------------ 9, 10 comments

    @Test
    void aFinishedExecutionWhoseCommentWasNeverPostedGetsItsCommentAfterARestart() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.COMPLETED, null, B);
        App app = new App(COMMENT_ONLY);
        Report r = app.reconciler.reconcile();
        assertEquals(1, r.commentsScheduled());
        assertTrue(api.calls.isEmpty(), "scheduling alone sends nothing: the comment is published in the background");
        commentQueue.runAll();
        assertEquals(1, api.count("create"));
        assertEquals(PrCommentStatus.POSTED, commentStates.find("acme/shop", 3).orElseThrow().status());
    }

    @Test
    void anExistingUpToDateCommentIsNotPostedAgain() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.COMPLETED, null, B);
        App app = new App(COMMENT_ONLY);
        app.reconciler.reconcile();
        commentQueue.runAll();
        assertEquals(1, api.count("create"));
        int callsBefore = api.calls.size();
        App restarted = new App(COMMENT_ONLY);
        Report r = restarted.reconciler.reconcile();
        assertEquals(0, r.commentsScheduled());
        assertEquals(1, r.commentsUpToDate());
        commentQueue.runAll();
        assertEquals(callsBefore, api.calls.size(), "no further GitHub call of any kind");
    }

    @Test
    void aCommentThatNoLongerMatchesTheStoredResultsIsUpdatedNotDuplicated() {
        long id = readyPr("d1", 3, B);
        App app = new App(COMMENT_ONLY);
        app.reconciler.reconcile(); // analysis-only comment
        commentQueue.runAll();
        row(id, ExecutionStatus.COMPLETED, null, B); // the run finished after the last post, then the process died
        Report r = new App(COMMENT_ONLY).reconciler.reconcile();
        assertEquals(1, r.commentsScheduled());
        commentQueue.runAll();
        assertEquals(1, api.count("create"));
        assertEquals(1, api.count("update"));
        assertEquals(1, api.comments.size());
    }

    @Test
    void aRunThatIsStillQueuedOrRunningIsNotCommentedByReconciliation() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.QUEUED, null, B);
        Report r = new App(COMMENT_ONLY).reconciler.reconcile();
        assertEquals(0, r.commentsScheduled());
        assertTrue(commentQueue.tasks.isEmpty());
    }

    // ------------------------------------------------------------------ 11 idempotence

    @Test
    void repeatedReconciliationChangesNothingTheSecondTime() {
        long id = readyPr("d1", 3, B);
        App app = new App(BOTH);
        assertEquals(1, app.reconciler.reconcile().executionsRequested());
        runQueued();
        commentQueue.runAll();
        long creates = api.count("create");
        for (int i = 0; i < 3; i++) {
            App again = new App(BOTH);
            Report r = again.reconciler.reconcile();
            assertEquals(0, r.executionsRequested(), "pass " + i);
            runQueued();
            commentQueue.runAll();
        }
        assertEquals(1, sandboxRuns.size());
        assertEquals(creates, api.count("create"));
        assertEquals(1, api.comments.size());
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
    }

    // ------------------------------------------------------------------ 12, 13 flags

    @Test
    void withAllSwitchesOffReconciliationReadsAndSendsNothing() {
        long id = readyPr("d1", 3, B);
        Report r = new App(WorkflowSettings.OFF).reconciler.reconcile();
        assertEquals(new Report(false, 0, 0, 0, 0, 0, 0, 0, 0, 0), r);
        runQueued();
        assertTrue(store.latest(id).isEmpty());
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(api.calls.isEmpty());
        assertTrue(commentQueue.tasks.isEmpty());
    }

    @Test
    void runTestsOnPushAloneDoesNothing() {
        long id = ready("p1", WebhookEvent.Kind.PUSH, null, B);
        new App(new WorkflowSettings(false, false, true)).reconciler.reconcile();
        assertTrue(store.latest(id).isEmpty());
    }

    @Test
    void autoCommentOnButCommentsDisabledNeverTouchesGitHub() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.COMPLETED, null, B);
        commentsEnabled = false;
        Report r = new App(COMMENT_ONLY).reconciler.reconcile();
        assertEquals(0, r.commentsScheduled());
        commentQueue.runAll();
        assertTrue(api.calls.isEmpty());
    }

    @Test
    void autoRunOffStillRepairsMissingCommentsButRequestsNoExecution() {
        long id = readyPr("d1", 3, B);
        Report r = new App(COMMENT_ONLY).reconciler.reconcile();
        assertEquals(0, r.executionsRequested());
        assertEquals(1, r.commentsScheduled());
        assertTrue(store.latest(id).isEmpty(), "no execution row, not even a decline");
    }

    @Test
    void autoCommentOffRequestsExecutionButSchedulesNoComment() {
        readyPr("d1", 3, B);
        Report r = new App(RUN_ONLY).reconciler.reconcile();
        runQueued();
        assertEquals(1, r.executionsRequested());
        assertEquals(0, r.commentsScheduled());
        assertTrue(commentQueue.tasks.isEmpty());
        assertTrue(api.calls.isEmpty());
    }

    @Test
    void bothSwitchesOnRunAndCommentOnce() {
        long id = readyPr("d1", 3, B);
        App app = new App(BOTH);
        app.reconciler.reconcile();
        runQueued();
        commentQueue.runAll();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
        assertTrue(api.count("create") >= 1 && api.comments.size() == 1);
    }

    // ------------------------------------------------------------------ push, supersession, scope

    @Test
    void pushesAreSkippedUnlessPushExecutionIsOnAndThenNoDeclineIsStoredForThem() {
        long id = ready("p1", WebhookEvent.Kind.PUSH, null, B);
        new App(RUN_ONLY).reconciler.reconcile();
        assertTrue(store.latest(id).isEmpty(), "off by configuration, so nothing is recorded");
        Report r = new App(new WorkflowSettings(true, false, true)).reconciler.reconcile();
        runQueued();
        assertEquals(1, r.executionsRequested());
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
    }

    @Test
    void anAnalysisReplacedByANewerOneIsNotExecutedOrCommentedButTheNewestIs() {
        long old = readyPr("d1", 3, B);
        long newest = readyPr("d2", 3, C);
        Report r = new App(BOTH).reconciler.reconcile();
        runQueued();
        commentQueue.runAll();
        assertTrue(store.latest(old).isEmpty());
        assertEquals(ExecutionStatus.COMPLETED, store.latest(newest).orElseThrow().status());
        assertEquals(1, sandboxRuns.size());
        assertEquals(1, api.comments.size());
        assertEquals(1, r.executionsRequested());
    }

    @Test
    void analysesOutsideTheLookbackAreIgnored() {
        long id = readyPr("d1", 3, B);
        reconcilerClock = Clock.offset(Clock.systemUTC(), Duration.ofHours(2)); // two hours later
        App app = new App(RUN_ONLY, true, 5, new StartupReconciler.Limits(Duration.ofHours(1), 20, 3));
        assertEquals(0, app.reconciler.reconcile().examined());
        assertTrue(store.latest(id).isEmpty());
        reconcilerClock = Clock.offset(Clock.systemUTC(), Duration.ofMinutes(30));
        App within = new App(RUN_ONLY, true, 5, new StartupReconciler.Limits(Duration.ofHours(1), 20, 3));
        assertEquals(1, within.reconciler.reconcile().examined(), "30 minutes old is inside a one hour lookback");
    }

    @Test
    void atMostMaxItemsAreRequestedInOnePass() {
        for (int i = 0; i < 5; i++) {
            readyPr("d" + i, 10 + i, B);
        }
        App app = new App(RUN_ONLY, true, 10, new StartupReconciler.Limits(Duration.ofHours(1), 2, 3));
        assertEquals(2, app.reconciler.reconcile().executionsRequested());
    }

    @Test
    void incompleteAnalysisOrTestImpactIsNotReconciledAndNotCommented() {
        long noTia = runs.accept(new RunRequest("a", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 3, A, B)).runId();
        runs.complete(noTia, impact());
        long staleTia = runs.accept(new RunRequest("b", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 4, A, B)).runId();
        runs.complete(staleTia, impact());
        tia.complete(staleTia, C, report());
        long failedTia = runs.accept(new RunRequest("c", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 5, A, B)).runId();
        runs.complete(failedTia, impact());
        tia.fail(failedTia, B, "boom");
        Report r = new App(BOTH).reconciler.reconcile();
        runQueued();
        commentQueue.runAll();
        assertEquals(0, r.executionsRequested());
        assertEquals(0, r.commentsScheduled());
        assertTrue(store.latest(noTia).isEmpty() && store.latest(staleTia).isEmpty() && store.latest(failedTia).isEmpty());
        assertTrue(api.calls.isEmpty());
    }

    // ------------------------------------------------------------------ 14 partial failure and recovery

    @Test
    void aFailedCommentIsRetriedByTheNextReconciliationUntilTheAttemptLimit() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.COMPLETED, null, B);
        App app = new App(COMMENT_ONLY);
        api.failNext = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "GitHub is down");
        app.reconciler.reconcile();
        commentQueue.runAll();
        assertEquals(PrCommentStatus.FAILED, commentStates.find("acme/shop", 3).orElseThrow().status());
        assertEquals(1, commentStates.find("acme/shop", 3).orElseThrow().attempts());
        // the next start: GitHub is back
        Report r = new App(COMMENT_ONLY).reconciler.reconcile();
        assertEquals(1, r.commentsScheduled());
        commentQueue.runAll();
        assertEquals(PrCommentStatus.POSTED, commentStates.find("acme/shop", 3).orElseThrow().status());
        assertEquals(1, api.comments.size());
        assertEquals(1, runs.find(id).stream().count());
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status(), "the stored result survived the failure");
    }

    @Test
    void aCommentThatKeepsFailingIsGivenUpAfterTheAttemptLimit() {
        long id = readyPr("d1", 3, B);
        row(id, ExecutionStatus.COMPLETED, null, B);
        StartupReconciler.Limits twice = new StartupReconciler.Limits(Duration.ofHours(1), 20, 2);
        for (int i = 0; i < 2; i++) {
            api.failNext = new GitHubApiException(GitHubApiException.Kind.TEMPORARY_FAILURE, "down");
            new App(COMMENT_ONLY, true, 5, twice).reconciler.reconcile();
            commentQueue.runAll();
        }
        assertEquals(2, commentStates.find("acme/shop", 3).orElseThrow().attempts());
        Report r = new App(COMMENT_ONLY, true, 5, twice).reconciler.reconcile();
        assertEquals(0, r.commentsScheduled());
        assertEquals(1, r.commentRetriesExhausted());
        commentQueue.runAll();
        assertEquals(0, api.comments.size());
    }

    @Test
    void aFailingHeadLookupFailsClosedAndTheCommentPassStillRuns() {
        long id = readyPr("d1", 3, B);
        row(readyPr("d2", 4, B), ExecutionStatus.COMPLETED, null, B);
        inRequest = () -> {
            throw new IllegalStateException("boom");
        };
        Report r = new App(BOTH).reconciler.reconcile();
        assertEquals(1, r.declinesRecorded());
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"), "unknown means fork: never executed");
        assertTrue(sandboxRuns.isEmpty());
        assertEquals(1, r.commentsScheduled(), "the finished run of the other pull request was still reported");
    }

    // ------------------------------------------------------------------ 15 concurrency

    @Test
    void anOverlappingPassReturnsImmediatelyAndDoesNothing() throws Exception {
        readyPr("d1", 3, B);
        App app = new App(RUN_ONLY);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        inRequest = () -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        AtomicReference<Report> first = new AtomicReference<>();
        Thread t = new Thread(() -> first.set(app.reconciler.reconcile()));
        t.start();
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        Report second = app.reconciler.reconcile();
        assertTrue(second.skipped());
        release.countDown();
        t.join(10_000);
        assertFalse(first.get().skipped());
        assertEquals(1, first.get().executionsRequested());
        runQueued();
        assertEquals(1, sandboxRuns.size());
    }

    @Test
    void twoApplicationsReconcilingAtTheSameTimeCreateOneExecution() throws Exception {
        // not a supported deployment (one instance per database), but a double start must still not duplicate a run
        readyPr("d1", 3, B);
        App a = new App(RUN_ONLY);
        App b = new App(RUN_ONLY);
        CountDownLatch go = new CountDownLatch(1);
        Thread ta = new Thread(() -> {
            await(go);
            a.reconciler.reconcile();
        });
        Thread tb = new Thread(() -> {
            await(go);
            b.reconciler.reconcile();
        });
        ta.start();
        tb.start();
        go.countDown();
        ta.join(10_000);
        tb.join(10_000);
        runQueued();
        assertEquals(1, sandboxRuns.size());
        assertEquals(1, exports.size());
    }

    private static void await(CountDownLatch l) {
        try {
            l.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ background start

    @Test
    void startInRunsOnTheGivenExecutorAndNeverThrows() {
        readyPr("d1", 3, B);
        App app = new App(RUN_ONLY);
        List<Runnable> tasks = new ArrayList<>();
        app.reconciler.startIn(tasks::add);
        assertTrue(store.latest(1).isEmpty(), "start-up is not held up: nothing ran yet");
        tasks.forEach(Runnable::run);
        assertTrue(store.latest(1).isPresent());
        assertTrue(log.stream().anyMatch(m -> m.startsWith("Start-up reconciliation")));
    }
}
