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
 * Milestone 7.4c end to end with the real runner and stores: analysis and test impact are stored, the coordinator asks
 * the runner, results are stored, and comments are scheduled. A fake sandbox and a fake comment publisher are used
 * throughout: nothing here shows that Docker isolation or GitHub works.
 */
class PipelineWorkflowTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String C = "c".repeat(40);

    @TempDir
    Path temp;

    final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    final InMemoryTestExecutionStore store = new InMemoryTestExecutionStore();
    final List<Runnable> queue = new ArrayList<>();
    final List<String> sandboxRuns = new ArrayList<>();
    final List<String> exports = new ArrayList<>();
    final AtomicInteger finishedHook = new AtomicInteger();
    boolean sandboxFails;
    final CommentFakes.Manual commentQueue = new CommentFakes.Manual();
    final CommentFakes.FakePublisher publisher = new CommentFakes.FakePublisher();
    Optional<String> headRepository = Optional.of("acme/shop");
    /** Called each time the exporter runs, so a test can make the pull request move on in the middle of a run. */
    Runnable duringExport = () -> {
    };

    private TestExecutionRunner runner(boolean enabled, int maxPending) {
        ExecutionSandbox sandbox = new ExecutionSandbox() {
            @Override
            public SandboxResult run(SandboxRequest request) {
                sandboxRuns.add(request.containerName());
                if (sandboxFails) {
                    throw new IllegalStateException("sandbox exploded");
                }
                return new SandboxResult(SandboxResult.Kind.EXITED, 0,
                        zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), false, "", false, 5, null);
            }

            @Override
            public int removeLeftovers() {
                return 0;
            }
        };
        TestExecutionRunner r = new TestExecutionRunner(runs, tia, store, queue::add, enabled,
                () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                (run, target) -> {
                    exports.add(run.headSha());
                    java.nio.file.Files.writeString(target.resolve("pom.xml"), "<project/>");
                    duringExport.run();
                }, run -> headRepository, new Redactor(), maxPending, temp);
        r.onFinished(run -> finishedHook.incrementAndGet());
        return r;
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

    /** A completed pull request analysis (with matching test impact) of the given head. */
    private long pullRequest(String delivery, int number, String head) {
        long id = runs.accept(new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", number, A, head))
                .runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        tia.complete(id, head, report());
        return id;
    }

    /** The coordinator wired the way {@code WorkflowWiring} does it. */
    private PipelineCoordinator wire(TestExecutionRunner r, WorkflowSettings settings) {
        r.supersededWhen(new AnalysisSupersession(runs));
        r.automaticPushes(settings.runTestsOnPush());
        CommentScheduler comments = new CommentScheduler(publisher, settings.autoComment(), commentQueue, m -> {
        });
        PipelineCoordinator c = new PipelineCoordinator(settings, runs, tia, store, r::requestAutomatic, comments, m -> {
        });
        r.onFinished(c::executionFinished);
        return c;
    }

    private long push(String delivery, String head) {
        long id = runs.accept(new RunRequest(delivery, WebhookEvent.Kind.PUSH, "acme/shop", "main", null, A, head)).runId();
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        tia.complete(id, head, report());
        return id;
    }

    // ------------------------------------------------------------------ the whole path

    @Test
    void aSameRepositoryPullRequestRunsItsSelectedTestsAndIsCommentedQueuedThenFinal() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, false));
        assertEquals(Outcome.REQUESTED, c.afterImpact(id));
        assertEquals(1, commentQueue.tasks.size(), "the queued report");
        assertTrue(sandboxRuns.isEmpty(), "the webhook thread did not run the tests");
        commentQueue.runAll();
        runQueued();
        TestExecutionRun run = store.latest(id).orElseThrow();
        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(1, sandboxRuns.size());
        assertEquals(1, commentQueue.tasks.size(), "the final report");
        commentQueue.runAll();
        assertEquals(List.of(id, id), publisher.published);
    }

    @Test
    void withTheDefaultSwitchesNothingIsExecutedOrCommented() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), WorkflowSettings.OFF);
        assertEquals(Outcome.AUTO_RUN_DISABLED, c.afterImpact(id));
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty());
        assertTrue(store.latest(id).isEmpty(), "not even a decline is stored while the feature is off");
        assertTrue(commentQueue.tasks.isEmpty());
    }

    @Test
    void autoCommentAloneCommentsTheAnalysisButExecutesNothing() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(false, true, false));
        c.afterImpact(id);
        commentQueue.runAll();
        assertEquals(List.of(id), publisher.published);
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(store.latest(id).isEmpty());
    }

    @Test
    void autoRunWithExecutionDisabledStoresTheDeclineAndRunsNothing() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(false, 3), new WorkflowSettings(true, false, false));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(id));
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("EXECUTION_DISABLED"));
        assertTrue(sandboxRuns.isEmpty());
    }

    // ------------------------------------------------------------------ push versus pull request

    @Test
    void pushesAreDeclinedByDefaultEvenWithAutoRunOn() {
        long id = push("p1", B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, false));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(id));
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("PUSH_EXECUTION_DISABLED"));
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty());
    }

    @Test
    void pushesRunOnlyWhenBothSwitchesAreOn() {
        long id = push("p1", B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, true));
        assertEquals(Outcome.REQUESTED, c.afterImpact(id));
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
    }

    @Test
    void runTestsOnPushAloneNeverExecutesAnything() {
        long id = push("p1", B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(false, false, true));
        assertEquals(Outcome.AUTO_RUN_DISABLED, c.afterImpact(id));
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(store.latest(id).isEmpty());
    }

    @Test
    void aManualRequestForAPushStillWorksWhilePushAutomationIsOff() {
        long id = push("p1", B);
        TestExecutionRunner r = runner(true, 3);
        wire(r, new WorkflowSettings(true, false, false));
        assertEquals(Start.STARTED, r.request(id, false).start());
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
    }

    @Test
    void aForkPullRequestIsNeverExecutedAndTheDeclineIsCommented() {
        long id = pullRequest("d1", 3, B);
        headRepository = Optional.of("mallory/shop");
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, true));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(id));
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("FORK_PR_NOT_ALLOWED"));
        runQueued();
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty(), "fork code is never exported");
        commentQueue.runAll();
        assertEquals(List.of(id), publisher.published);
    }

    @Test
    void anUnknownHeadRepositoryIsNeverExecuted() {
        long id = pullRequest("d1", 3, B);
        headRepository = Optional.empty();
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, true));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(id));
        assertTrue(store.latest(id).orElseThrow().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"));
        assertTrue(sandboxRuns.isEmpty());
    }

    // ------------------------------------------------------------------ duplicates

    @Test
    void repeatedNotificationsForTheSameAnalysisCreateExactlyOneRun() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, false));
        assertEquals(Outcome.REQUESTED, c.afterImpact(id));
        assertEquals(Outcome.ALREADY_ATTEMPTED, c.afterImpact(id), "queued");
        runQueued();
        assertEquals(Outcome.ALREADY_ATTEMPTED, c.afterImpact(id), "finished");
        assertEquals(1, sandboxRuns.size());
        assertTrue(store.find(1).isPresent() && store.find(2).isEmpty(), "exactly one run row exists");
    }

    @Test
    void aRedeliveredAnalysisThatAlreadyHasARunIsNotExecutedAgain() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, false));
        c.afterImpact(id);
        runQueued();
        // the analysis is retried (redelivery) and finishes again: the same analysis id, the same commit
        c.afterImpact(id);
        runQueued();
        assertEquals(1, sandboxRuns.size());
    }

    // ------------------------------------------------------------------ queue, supersession, failures

    @Test
    void aFullQueueIsStoredAsADeclineAndIsNotRetriedAutomatically() {
        long a = pullRequest("d1", 3, B);
        long b = pullRequest("d2", 4, C);
        PipelineCoordinator c = wire(runner(true, 1), new WorkflowSettings(true, true, false));
        assertEquals(Outcome.REQUESTED, c.afterImpact(a));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(b));
        assertTrue(store.latest(b).orElseThrow().reason().startsWith("QUEUE_FULL"));
        runQueued();
        assertEquals(Outcome.ALREADY_ATTEMPTED, c.afterImpact(b), "room appeared, but the decision stands");
        runQueued();
        assertEquals(1, sandboxRuns.size(), "only the first analysis ran");
    }

    @Test
    void aSupersededAnalysisIsStoppedBeforeItsContainerAndBothAreReported() {
        long old = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, false));
        assertEquals(Outcome.REQUESTED, c.afterImpact(old));
        long newer = pullRequest("d2", 3, C);
        runQueued();
        assertTrue(store.latest(old).orElseThrow().reason().startsWith("SUPERSEDED_BY_NEWER_ANALYSIS"));
        assertTrue(sandboxRuns.isEmpty());
        assertEquals(Outcome.REQUESTED, c.afterImpact(newer));
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(newer).orElseThrow().status());
        assertEquals(1, sandboxRuns.size());
    }

    @Test
    void aSupersededAnalysisIsDeclinedAtRequestTime() {
        long old = pullRequest("d1", 3, B);
        pullRequest("d2", 3, C);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, false));
        assertEquals(Outcome.DECLINE_RECORDED, c.afterImpact(old));
        assertTrue(store.latest(old).orElseThrow().reason().startsWith("SUPERSEDED_BY_NEWER_ANALYSIS"));
    }

    @Test
    void aFailedExecutionIsStoredReportedAndNeverRerunAutomatically() {
        long id = pullRequest("d1", 3, B);
        sandboxFails = true;
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, false));
        c.afterImpact(id);
        commentQueue.runAll();
        runQueued();
        assertEquals(ExecutionStatus.FAILED, store.latest(id).orElseThrow().status());
        sandboxFails = false;
        assertEquals(Outcome.ALREADY_ATTEMPTED, c.afterImpact(id));
        runQueued();
        assertEquals(1, sandboxRuns.size());
        commentQueue.runAll();
        assertEquals(List.of(id, id), publisher.published, "queued report, then the failure report");
    }

    @Test
    void anInterruptedExecutionIsNeverRerunAutomatically() {
        long id = pullRequest("d1", 3, B);
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, false, false));
        c.afterImpact(id);
        // the process stops with the run queued: the next start marks it INTERRUPTED (milestone 7.2)
        TestExecutionRunner restarted = runner(true, 3);
        queue.clear();
        restarted.recoverStale();
        wire(restarted, new WorkflowSettings(true, false, false));
        assertEquals(ExecutionStatus.INTERRUPTED, store.latest(id).orElseThrow().status());
        PipelineCoordinator again = wire(restarted, new WorkflowSettings(true, false, false));
        assertEquals(Outcome.ALREADY_ATTEMPTED, again.afterImpact(id));
        assertTrue(sandboxRuns.isEmpty());
    }

    @Test
    void aGitHubFailureLosesNoStoredResult() {
        long id = pullRequest("d1", 3, B);
        publisher.apiFailure = new com.repoimpact.pr.GitHubApiException(
                com.repoimpact.pr.GitHubApiException.Kind.TEMPORARY_FAILURE, "GitHub is down");
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, false));
        c.afterImpact(id);
        runQueued();
        commentQueue.runAll(); // every publish fails; nothing may throw
        TestExecutionRun run = store.latest(id).orElseThrow();
        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(1, tia.findRun(id).stream().count());
        assertEquals(runs.find(id).orElseThrow().status(), com.repoimpact.store.RunStatus.COMPLETED);
    }

    @Test
    void notReadyStagesRequestNothing() {
        long id = runs.accept(new RunRequest("d1", WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "f", 3, A, B)).runId();
        PipelineCoordinator c = wire(runner(true, 3), new WorkflowSettings(true, true, false));
        assertEquals(Outcome.ANALYSIS_NOT_READY, c.afterImpact(id));
        runs.complete(id, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(id));
        tia.complete(id, C, report()); // another commit
        assertEquals(Outcome.TEST_IMPACT_NOT_READY, c.afterImpact(id));
        assertTrue(store.latest(id).isEmpty());
        assertTrue(commentQueue.tasks.isEmpty());
    }

    // ------------------------------------------------------------------ manual compatibility

    @Test
    void manualRequestsAndTheirResultsBehaveAsBeforeAndAreCommentedOnlyWithAutoComment() {
        long id = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(true, 3);
        wire(r, new WorkflowSettings(false, false, false));
        Requested requested = r.request(id, false);
        assertEquals(Start.STARTED, requested.start());
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.latest(id).orElseThrow().status());
        assertTrue(commentQueue.tasks.isEmpty(), "auto-comment is off");

        long other = pullRequest("d2", 4, C);
        TestExecutionRunner r2 = runner(true, 3);
        wire(r2, new WorkflowSettings(false, true, false));
        r2.request(other, false);
        runQueued();
        commentQueue.runAll();
        assertEquals(List.of(other), publisher.published, "a finished manual run is reported when auto-comment is on");
    }

    @Test
    void aManualRequestForAFullQueueStillStoresNothingWithTheCoordinatorWired() {
        long a = pullRequest("d1", 3, B);
        long b = pullRequest("d2", 4, C);
        TestExecutionRunner r = runner(true, 1);
        wire(r, new WorkflowSettings(true, true, true));
        assertEquals(Start.STARTED, r.request(a, false).start());
        assertEquals(Start.BUSY, r.request(b, false).start());
        assertTrue(store.latest(b).isEmpty());
    }
}
