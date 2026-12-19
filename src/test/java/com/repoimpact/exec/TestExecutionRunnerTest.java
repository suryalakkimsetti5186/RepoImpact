package com.repoimpact.exec;

import com.repoimpact.exec.TestExecutionRunner.Engine;
import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
import com.repoimpact.git.ChangeSet;
import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.store.EnqueueResult;
import com.repoimpact.store.ExecutionFinish;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.NewExecutionRun;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.TestExecutionResult;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static com.repoimpact.exec.ZipSupport.fail;
import static com.repoimpact.exec.ZipSupport.pass;
import static com.repoimpact.exec.ZipSupport.result;
import static com.repoimpact.exec.ZipSupport.suite;
import static com.repoimpact.exec.ZipSupport.zip;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The runner with a fake sandbox: every status and failure path, fork and commit checks, duplicates, saturation and
 * recovery. Nothing here runs Docker, so nothing here shows that real isolation works.
 */
class TestExecutionRunnerTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String PAY = "shop.PaymentServiceTest#processPayment()";
    private static final String ORDER = "shop.OrderServiceTest#createOrder()";
    private static final String LOW = "shop.ReportTest#prints()";

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ fakes

    static final class FakeSandbox implements ExecutionSandbox {
        final List<SandboxRequest> requests = new ArrayList<>();
        final AtomicInteger leftoverCalls = new AtomicInteger();
        SandboxResult next;
        RuntimeException failure;

        @Override
        public SandboxResult run(SandboxRequest request) {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return next;
        }

        @Override
        public int removeLeftovers() {
            leftoverCalls.incrementAndGet();
            return 0;
        }
    }

    static SandboxResult exited(byte[] zip, String log) {
        return new SandboxResult(SandboxResult.Kind.EXITED, 0, zip, false, log, false, 50, null);
    }

    /** Exports a tiny Maven project, remembers what was asked for and where. */
    static final class FakeExporter implements TestExecutionRunner.SourceExporter {
        final List<String> shas = new ArrayList<>();
        final List<Path> targets = new ArrayList<>();
        String buildFile = "pom.xml";
        IOException failure;

        @Override
        public void export(com.repoimpact.store.RunRecord run, Path target) throws IOException {
            shas.add(run.headSha());
            targets.add(target);
            if (failure != null) {
                throw failure;
            }
            Files.writeString(target.resolve(buildFile), "<project/>");
        }
    }

    final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    InMemoryTestExecutionStore store = new InMemoryTestExecutionStore();
    final FakeSandbox sandbox = new FakeSandbox();
    final FakeExporter exporter = new FakeExporter();
    final List<Runnable> queue = new ArrayList<>();
    final AtomicInteger engineBuilt = new AtomicInteger();
    Optional<String> headRepository = Optional.of("acme/shop");
    final AtomicInteger headLookups = new AtomicInteger();

    private TestExecutionRunner runner(boolean enabled, int maxPending) {
        Supplier<Engine> engine = () -> {
            engineBuilt.incrementAndGet();
            return new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol")));
        };
        return new TestExecutionRunner(runs, tia, store, queue::add, enabled, engine, exporter, run -> {
            headLookups.incrementAndGet();
            return headRepository;
        }, new Redactor(), maxPending, temp);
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

    private TestExecutionRun runAndLoad(TestExecutionRunner runner, long analysis) {
        Requested r = runner.request(analysis, false);
        assertEquals(Start.STARTED, r.start());
        runQueued();
        return store.find(r.run().id()).orElseThrow();
    }

    // ------------------------------------------------------------------ executed paths

    @Test
    void successfulRunIsCompletedWithCountsAndPerTestResults() {
        long id = analysis("d1");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "BUILD SUCCESS");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);

        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(2, run.selected());
        assertEquals(2, run.executed());
        assertEquals(2, run.passed());
        assertEquals(0, run.failed());
        assertEquals(0, run.notRun());
        assertEquals("MAVEN", run.buildTool());
        assertEquals("BUILD SUCCESS", run.log());
        assertNotNull(run.finishedAt());
        assertNotNull(run.durationMillis());
        assertEquals(2, store.results(run.id(), TestOutcome.PASSED, 0, 10).total());
        assertEquals(List.of(PAY, ORDER), run.selectedTestIds());
    }

    @Test
    void testsAreRunAgainstTheExactAnalysedCommitInsideTheSandboxOnly() throws Exception {
        long id = analysis("d2");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);

        assertEquals(List.of(B), exporter.shas, "the tree is exported at the analysed head commit");
        assertEquals(B, run.headSha());
        assertEquals(1, sandbox.requests.size());
        SandboxRequest req = sandbox.requests.get(0);
        assertEquals(exporter.targets.get(0), req.tree());
        assertTrue(req.arguments().get(0).startsWith("-Dtest=shop.PaymentServiceTest#processPayment"));
        assertTrue(req.containerName().matches("ri-" + run.id() + "-[0-9a-f]{12}"));
    }

    @Test
    void theExportedTreeIsDeletedAfterEveryOutcome() {
        long ok = analysis("d3a");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), "");
        runAndLoad(runner(true, 5), ok);
        assertFalse(Files.exists(exporter.targets.get(0)));

        long boom = analysis("d3b");
        sandbox.failure = new IllegalStateException("boom");
        runAndLoad(runner(true, 5), boom);
        assertFalse(Files.exists(exporter.targets.get(1)));
    }

    @Test
    void failingTestsAreStillACompletedRunWithTheFailureDetails() {
        long id = analysis("d4");
        sandbox.next = exited(zip(result(1, suite(pass("shop.PaymentServiceTest", "processPayment"),
                fail("shop.OrderServiceTest", "createOrder", "expected 5 but was 6")))), "[ERROR] Tests run: 2, Failures: 1");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);

        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(1, run.passed());
        assertEquals(1, run.failed());
        TestExecutionResult failed = store.results(run.id(), TestOutcome.FAILED, 0, 10).items().get(0);
        assertEquals(ORDER, failed.testId());
        assertEquals("expected 5 but was 6", failed.failureMessage());
    }

    @Test
    void buildFailureIsNotATestResultAndNothingIsClaimedToHaveRun() {
        long id = analysis("d5");
        sandbox.next = exited(zip(result(1)), "[ERROR] COMPILATION ERROR : cannot find symbol");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);

        assertEquals(ExecutionStatus.BUILD_FAILED, run.status());
        assertEquals(0, run.passed());
        assertEquals(0, run.executed());
        assertEquals(2, run.notRun());
        assertEquals(2, store.results(run.id(), TestOutcome.NOT_RUN, 0, 10).total());
    }

    @Test
    void aSuccessfulBuildWithoutReportsIsNeverReportedAsSuccess() {
        long id = analysis("d6");
        sandbox.next = exited(zip(result(0)), "BUILD SUCCESS");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("NO_TESTS_EXECUTED"));
        assertEquals(0, run.passed());
        assertEquals(2, run.notRun());
    }

    @Test
    void selectedTestsWithoutAReportAreNotRunEvenWhenOthersPassed() {
        long id = analysis("d7");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), "");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.COMPLETED, run.status());
        assertEquals(1, run.passed());
        assertEquals(1, run.notRun());
    }

    @Test
    void timeoutIsTimedOutNotFailedTests() {
        long id = analysis("d8");
        sandbox.next = new SandboxResult(SandboxResult.Kind.TIMED_OUT, null, null, false, "still compiling", false, 600000, null);
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.TIMED_OUT, run.status());
        assertEquals(0, run.passed());
        assertEquals(2, run.notRun());
        assertEquals("still compiling", run.log());
    }

    @Test
    void interruptionIsRecordedAsInterrupted() {
        long id = analysis("d9");
        sandbox.next = new SandboxResult(SandboxResult.Kind.INTERRUPTED, null, null, false, "", false, 10, null);
        assertEquals(ExecutionStatus.INTERRUPTED, runAndLoad(runner(true, 5), id).status());
    }

    @Test
    void sandboxStartFailureIsAnInfrastructureFailure() {
        long id = analysis("d10");
        sandbox.next = SandboxResult.startFailed("could not start the docker client (IOException)", 3);
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("SANDBOX_START_FAILED"));
        assertEquals(2, run.notRun());
    }

    @Test
    void anExceptionInsideTheRunBecomesFailedWithARedactedMessage() {
        long id = analysis("d11");
        sandbox.failure = new IllegalStateException("clone failed for https://user:pw99@host/x with ghp_abcdefghijklmnopqrstuvwxyz0123");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("INTERNAL_ERROR: IllegalStateException"));
        assertFalse(run.error().contains("pw99"));
        assertFalse(run.error().contains("ghp_"));
        assertEquals(2, run.notRun());
    }

    @Test
    void anExportFailureBecomesFailedAndTheSandboxIsNeverCalled() {
        long id = analysis("d12");
        exporter.failure = new IOException("git archive failed");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(sandbox.requests.isEmpty());
        assertFalse(Files.exists(exporter.targets.get(0)));
    }

    @Test
    void anUnreadableResultIsFailedNotPassed() {
        long id = analysis("d13");
        sandbox.next = exited("this is not a zip".getBytes(), "log");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertEquals(0, run.passed());
        assertEquals(2, run.notRun());
        assertNotNull(run.error());
    }

    @Test
    void anUnsupportedBuildToolIsNotExecutedAndTheSandboxIsNotCalled() {
        long id = analysis("d14");
        exporter.buildFile = "build.gradle";
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.NOT_EXECUTED, run.status());
        assertTrue(run.reason().startsWith("UNSUPPORTED_BUILD_TOOL"));
        assertTrue(sandbox.requests.isEmpty());
        assertEquals(2, run.notRun());
    }

    @Test
    void logsAndFailureDetailsAreRedactedBeforeTheyAreStored() {
        long id = analysis("d15");
        sandbox.next = exited(zip(result(1, suite(fail("shop.PaymentServiceTest", "processPayment",
                "password=hunter2 rejected")))), "Authorization: Bearer abcdefghijklmnop\nGITHUB_TOKEN=ghp_abcdefghijklmnopqrstuvwxyz0123");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertFalse(run.log().contains("abcdefghijklmnop"));
        assertFalse(run.log().contains("ghp_"));
        TestExecutionResult failed = store.results(run.id(), TestOutcome.FAILED, 0, 10).items().get(0);
        assertFalse(failed.failureMessage().contains("hunter2"));
    }

    @Test
    void optionalTestsRunOnlyWhenAskedFor() {
        long id = analysis("d16");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder"), pass("shop.ReportTest", "prints")))), "");
        TestExecutionRunner r = runner(true, 5);
        Requested req = r.request(id, true);
        assertEquals(Start.STARTED, req.start());
        assertTrue(req.run().includeOptional());
        assertEquals(3, req.run().selected());
        runQueued();
        assertEquals(3, store.find(req.run().id()).orElseThrow().passed());
    }

    // ------------------------------------------------------------------ decisions made without running

    @Test
    void disabledExecutionIsRecordedAndNeverBuildsOrUsesTheSandbox() {
        long id = analysis("d20");
        TestExecutionRunner r = runner(false, 5);
        Requested first = r.request(id, false);
        assertEquals(Start.RECORDED, first.start());
        assertEquals(ExecutionStatus.NOT_EXECUTED, first.run().status());
        assertTrue(first.run().reason().startsWith("EXECUTION_DISABLED"));
        assertEquals(2, first.run().selected());
        assertNotNull(first.run().finishedAt());
        assertEquals(0, engineBuilt.get(), "the sandbox is never constructed while disabled");
        assertTrue(queue.isEmpty());
        assertTrue(exporter.shas.isEmpty());

        Requested second = r.request(id, false);
        assertEquals(Start.RECORDED, second.start());
        assertEquals(ExecutionStatus.SUPERSEDED, store.find(first.run().id()).orElseThrow().status());
        assertEquals(0, engineBuilt.get());
    }

    @Test
    void disabledExecutionStillRecordsWhenTestImpactIsMissing() {
        long id = analysis("d21", true, null, true);
        Requested r = runner(false, 5).request(id, false);
        assertEquals(Start.RECORDED, r.start());
        assertEquals(0, r.run().selected());
    }

    @Test
    void aPullRequestWithAnUnknownHeadRepositoryIsNotExecuted() {
        long id = analysis("d22");
        headRepository = Optional.empty();
        Requested r = runner(true, 5).request(id, false);
        assertEquals(Start.RECORDED, r.start());
        assertEquals(ExecutionStatus.NOT_EXECUTED, r.run().status());
        assertTrue(r.run().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"));
        assertTrue(queue.isEmpty());
        assertEquals(0, engineBuilt.get());
    }

    @Test
    void aLookupFailureCountsAsUnknown() {
        long id = analysis("d23");
        TestExecutionRunner r = new TestExecutionRunner(runs, tia, store, queue::add, true,
                () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                exporter, run -> {
                    throw new IllegalStateException("api down");
                }, new Redactor(), 5, temp);
        Requested req = r.request(id, false);
        assertEquals(Start.RECORDED, req.start());
        assertTrue(req.run().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"));
    }

    @Test
    void aForkPullRequestIsNotExecuted() {
        long id = analysis("d24");
        headRepository = Optional.of("mallory/shop");
        Requested r = runner(true, 5).request(id, false);
        assertEquals(Start.RECORDED, r.start());
        assertTrue(r.run().reason().startsWith("FORK_PR_NOT_ALLOWED"));
        assertTrue(queue.isEmpty());
        assertEquals(0, engineBuilt.get());
    }

    @Test
    void aSameRepositoryPullRequestIsExecutedAndTheNameIsComparedIgnoringCase() {
        long id = analysis("d25");
        headRepository = Optional.of("ACME/Shop");
        assertEquals(Start.STARTED, runner(true, 5).request(id, false).start());
    }

    @Test
    void pushRunsNeedNoHeadRepositoryLookup() {
        long id = analysis("d26", false, B, true);
        headRepository = Optional.empty();
        assertEquals(Start.STARTED, runner(true, 5).request(id, false).start());
        assertEquals(0, headLookups.get());
    }

    @Test
    void aTestImpactResultForAnotherCommitIsRefused() {
        long id = analysis("d27", true, A, true);
        Requested r = runner(true, 5).request(id, false);
        assertEquals(Start.NOT_READY, r.start());
        assertTrue(r.message().startsWith("TEST_IMPACT_STALE"));
        assertTrue(store.latest(id).isEmpty());
        assertTrue(queue.isEmpty());
    }

    @Test
    void nothingSelectedIsRecordedWithoutRunning() {
        long id = analysis("d28", true, B, false);
        Requested r = runner(true, 5).request(id, false);
        assertEquals(Start.RECORDED, r.start());
        assertTrue(r.run().reason().startsWith("NOTHING_SELECTED"));
        assertTrue(queue.isEmpty());
    }

    @Test
    void unknownIncompleteOrUnanalysedRunsAreNotReady() {
        TestExecutionRunner r = runner(true, 5);
        assertEquals(Start.NOT_FOUND, r.request(999, false).start());

        long pending = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", A, B,
                null, null, "pending"))).runId();
        assertEquals(Start.NOT_READY, r.request(pending, false).start());

        long noTia = analysis("d29", true, null, true);
        assertEquals(Start.NOT_READY, r.request(noTia, false).start());

        long running = analysis("d30", true, null, true);
        tia.markRunning(running, B);
        assertEquals(Start.NOT_READY, r.request(running, false).start());
        assertTrue(queue.isEmpty());
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void aSecondRequestReturnsTheActiveRunInsteadOfCreatingAnother() {
        long id = analysis("d40");
        TestExecutionRunner r = runner(true, 5);
        Requested first = r.request(id, false);
        Requested second = r.request(id, false);
        assertEquals(Start.STARTED, first.start());
        assertEquals(Start.EXISTING, second.start());
        assertEquals(first.run().id(), second.run().id());
        assertEquals(1, queue.size(), "only one execution was scheduled");

        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "");
        runQueued();
        Requested third = r.request(id, false);
        assertEquals(Start.STARTED, third.start(), "a finished run does not block a new one");
        assertTrue(third.run().id() != first.run().id());
        assertEquals(ExecutionStatus.SUPERSEDED, store.find(first.run().id()).orElseThrow().status());
    }

    @Test
    void aRunningRunIsAlsoReturned() {
        long id = analysis("d41");
        TestExecutionRunner r = runner(true, 5);
        Requested first = r.request(id, false);
        store.markRunning(first.run().id());
        Requested again = r.request(id, false);
        assertEquals(Start.EXISTING, again.start());
        assertEquals(ExecutionStatus.RUNNING, again.run().status());
    }

    @Test
    void aFullQueueIsBusyAndStoresNothingAndRecoversWhenWorkFinishes() {
        long a = analysis("d42a");
        long b = analysis("d42b");
        TestExecutionRunner r = runner(true, 1);
        assertEquals(Start.STARTED, r.request(a, false).start());
        Requested busy = r.request(b, false);
        assertEquals(Start.BUSY, busy.start());
        assertNull(busy.run());
        assertTrue(store.latest(b).isEmpty(), "a refused request leaves no run behind");

        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), "");
        runQueued();
        assertEquals(Start.STARTED, r.request(b, false).start());
    }

    @Test
    void aRejectedSubmissionIsBusyAndTheRunIsFailedNotLeftQueued() {
        long id = analysis("d43");
        TestExecutionRunner r = new TestExecutionRunner(runs, tia, store, command -> {
            throw new RejectedExecutionException("full");
        }, true, () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                exporter, run -> Optional.of("acme/shop"), new Redactor(), 5, temp);
        assertEquals(Start.BUSY, r.request(id, false).start());
        TestExecutionRun run = store.latest(id).orElseThrow();
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("EXECUTOR_REJECTED"));
        assertEquals(Start.BUSY, new TestExecutionRunner(runs, tia, store, command -> {
            throw new RejectedExecutionException("full");
        }, true, () -> null, exporter, x -> Optional.of("acme/shop"), new Redactor(), 5, temp).request(id, false).start());
    }

    @Test
    void aRunThatWasInterruptedBeforeItStartedIsNotExecuted() {
        long id = analysis("d44");
        TestExecutionRunner r = runner(true, 1);
        Requested q = r.request(id, false);
        store.interruptActive("INTERRUPTED: restart");
        runQueued();
        assertTrue(sandbox.requests.isEmpty());
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(q.run().id()).orElseThrow().status());
        long other = analysis("d45");
        assertEquals(Start.STARTED, r.request(other, false).start(), "the capacity was given back");
    }

    @Test
    void ifTheStoreFailsOnceTheRunStillEndsFailedInsteadOfStayingActive() {
        AtomicInteger calls = new AtomicInteger();
        store = new InMemoryTestExecutionStore() {
            @Override
            public synchronized boolean finish(long runId, ExecutionFinish f, List<TestExecutionResult> rows) {
                if (calls.incrementAndGet() == 1) {
                    throw new IllegalStateException("database went away");
                }
                return super.finish(runId, f, rows);
            }
        };
        long id = analysis("d46");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment")))), "");
        TestExecutionRun run = runAndLoad(runner(true, 5), id);
        assertEquals(ExecutionStatus.FAILED, run.status());
        assertTrue(run.reason().startsWith("INTERNAL_ERROR"));
        assertEquals(2, calls.get());
    }

    // ------------------------------------------------------------------ start-up recovery

    @Test
    void startupRecoveryInterruptsActiveRunsAndRemovesLeftoverContainers() {
        long a = analysis("d50a");
        long b = analysis("d50b");
        long queued = store.enqueue(new NewExecutionRun(a, "acme/shop", 3, B, false, ExecutionStatus.QUEUED, null, List.of(PAY))).run().id();
        long running = store.enqueue(new NewExecutionRun(b, "acme/shop", 3, B, false, ExecutionStatus.QUEUED, null, List.of(PAY))).run().id();
        store.markRunning(running);

        int changed = runner(true, 5).recoverStale();
        assertEquals(2, changed);
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(queued).orElseThrow().status());
        assertEquals(ExecutionStatus.INTERRUPTED, store.find(running).orElseThrow().status());
        assertEquals(1, sandbox.leftoverCalls.get());
    }

    @Test
    void startupRecoveryWhileDisabledDoesNotTouchTheSandbox() {
        long a = analysis("d51");
        store.enqueue(new NewExecutionRun(a, "acme/shop", 3, B, false, ExecutionStatus.QUEUED, null, List.of(PAY)));
        assertEquals(1, runner(false, 5).recoverStale());
        assertEquals(0, engineBuilt.get());
        assertEquals(0, sandbox.leftoverCalls.get());
    }

    @Test
    void recoveryNeverThrowsEvenIfTheSandboxCleanupFails() {
        TestExecutionRunner r = new TestExecutionRunner(runs, tia, store, queue::add, true, () -> {
            throw new IllegalStateException("docker not installed");
        }, exporter, x -> Optional.empty(), new Redactor(), 5, temp);
        assertEquals(0, r.recoverStale());
    }

    @Test
    void enqueueResultOfAnExistingRunIsNotRecreated() {
        long id = analysis("d52");
        EnqueueResult first = store.enqueue(new NewExecutionRun(id, "acme/shop", 3, B, false, ExecutionStatus.QUEUED, null, List.of(PAY)));
        Requested r = runner(false, 5).request(id, false);
        assertEquals(Start.EXISTING, r.start(), "even while disabled an active run is reported, not duplicated");
        assertEquals(first.run().id(), r.run().id());
    }

    // ------------------------------------------------------------------ after-run hook (Phase 7.3; not connected to anything yet)

    @Test
    void theHookSeesEveryRunThatReachesAFinalStatusExactlyOnce() {
        long id = analysis("hook1");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "BUILD SUCCESS");
        List<TestExecutionRun> seen = new ArrayList<>();
        TestExecutionRunner r = runner(true, 5);
        r.onFinished(seen::add);
        Requested started = r.request(id, false);
        assertEquals(Start.STARTED, started.start());
        assertTrue(seen.isEmpty(), "nothing is reported while the run is only queued");
        runQueued();
        assertEquals(1, seen.size());
        assertEquals(ExecutionStatus.COMPLETED, seen.get(0).status());
        assertEquals(started.run().id(), seen.get(0).id());
    }

    @Test
    void theHookAlsoSeesRunsThatWereNotExecuted() {
        long id = analysis("hook2");
        List<TestExecutionRun> seen = new ArrayList<>();
        TestExecutionRunner r = runner(false, 5);
        r.onFinished(seen::add);
        assertEquals(Start.RECORDED, r.request(id, false).start());
        assertEquals(1, seen.size());
        assertEquals(ExecutionStatus.NOT_EXECUTED, seen.get(0).status());
        assertEquals(0, engineBuilt.get());
    }

    @Test
    void aFailingHookNeverChangesTheRun() {
        long id = analysis("hook3");
        sandbox.next = exited(zip(result(0, suite(pass("shop.PaymentServiceTest", "processPayment"),
                pass("shop.OrderServiceTest", "createOrder")))), "BUILD SUCCESS");
        TestExecutionRunner r = runner(true, 5);
        r.onFinished(run -> {
            throw new IllegalStateException("hook exploded with a secret");
        });
        TestExecutionRun run = runAndLoad(r, id);
        assertEquals(ExecutionStatus.COMPLETED, run.status());
    }

    @Test
    void withoutAHookNothingHappensAndNullRemovesIt() {
        long id = analysis("hook4");
        TestExecutionRunner r = runner(false, 5);
        r.onFinished(run -> {
            throw new IllegalStateException("should have been removed");
        });
        r.onFinished(null);
        assertEquals(Start.RECORDED, r.request(id, false).start());
    }
}
