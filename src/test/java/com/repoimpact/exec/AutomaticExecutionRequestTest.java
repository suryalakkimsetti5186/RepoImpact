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
 * Milestone 7.4b in the runner: declined attempts are stored with their reason (so recovery can tell "deliberately not
 * run" from "never tried"), and a run whose pull request has moved on is stopped just before its sandbox starts.
 * A fake sandbox is used throughout: nothing here shows that Docker isolation works.
 */
class AutomaticExecutionRequestTest {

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
    Optional<String> headRepository = Optional.of("acme/shop");
    /** Called each time the exporter runs, so a test can make the pull request move on in the middle of a run. */
    Runnable duringExport = () -> {
    };

    private TestExecutionRunner runner(boolean enabled, int maxPending) {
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

    private static void assertDeclined(TestExecutionRun run, String code) {
        assertEquals(com.repoimpact.exec.ExecutionStatus.NOT_EXECUTED, run.status());
        assertTrue(run.reason().startsWith(code + ": "), run.reason());
        assertFalse(run.status().isActive());
    }

    // ------------------------------------------------------------------ queue full

    @Test
    void aFullQueueIsStoredAsADeclinedRunForAutomaticRequests() {
        long a = pullRequest("d1", 3, B);
        long b = pullRequest("d2", 4, C);
        TestExecutionRunner r = runner(true, 1);
        assertEquals(Start.STARTED, r.requestAutomatic(a, false).start());
        Requested full = r.requestAutomatic(b, false);
        assertEquals(Start.RECORDED, full.start());
        assertDeclined(full.run(), "QUEUE_FULL");
        assertDeclined(store.latest(b).orElseThrow(), "QUEUE_FULL");
        assertTrue(queue.size() == 1, "only the first run was queued");
        assertTrue(finishedHook.get() >= 1, "a declined run is reported through the finished hook");
        runQueued();
        assertEquals(1, sandboxRuns.size());
    }

    @Test
    void aManualRequestForAFullQueueStillStoresNothing() {
        long a = pullRequest("d1", 3, B);
        long b = pullRequest("d2", 4, C);
        TestExecutionRunner r = runner(true, 1);
        assertEquals(Start.STARTED, r.request(a, false).start());
        Requested busy = r.request(b, false);
        assertEquals(Start.BUSY, busy.start());
        assertNull(busy.run());
        assertTrue(store.latest(b).isEmpty());
    }

    @Test
    void aDeclinedQueueFullRunIsAnAttemptThatLaterRecoveryCanSee() {
        long a = pullRequest("d1", 3, B);
        long b = pullRequest("d2", 4, C);
        TestExecutionRunner r = runner(true, 1);
        r.requestAutomatic(a, false);
        r.requestAutomatic(b, false);
        TestExecutionRun declined = store.latest(b).orElseThrow();
        assertFalse(declined.status().isActive(), "not QUEUED or RUNNING: nothing will ever finish it");
        assertEquals(ExecutionStatus.NOT_EXECUTED, declined.status());
        assertEquals(b, declined.analysisId());
    }

    // ------------------------------------------------------------------ eligibility through the runner

    @Test
    void automaticRequestsStoreTheSameDeclinesAsManualOnes() {
        long fork = pullRequest("d1", 3, B);
        headRepository = Optional.of("mallory/shop");
        TestExecutionRunner r = runner(true, 3);
        assertDeclined(r.requestAutomatic(fork, false).run(), "FORK_PR_NOT_ALLOWED");
        headRepository = Optional.empty();
        long unknown = pullRequest("d2", 4, B);
        assertDeclined(r.requestAutomatic(unknown, false).run(), "HEAD_REPOSITORY_UNKNOWN");
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(exports.isEmpty(), "a declined fork's code is never even exported");
    }

    @Test
    void disabledExecutionIsStoredAsADeclineForAutomaticRequests() {
        long a = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(false, 2);
        assertDeclined(r.requestAutomatic(a, false).run(), "EXECUTION_DISABLED");
    }

    @Test
    void aStaleTestImpactResultIsNotReadyAndStoresNothing() {
        long id = pullRequest("d1", 3, B);
        tia.complete(id, C, report());
        TestExecutionRunner r = runner(true, 2);
        Requested requested = r.requestAutomatic(id, false);
        assertEquals(Start.NOT_READY, requested.start());
        assertTrue(requested.message().startsWith("TEST_IMPACT_STALE"));
        assertTrue(store.latest(id).isEmpty());
    }

    // ------------------------------------------------------------------ supersession

    @Test
    void anAutomaticRequestForASupersededAnalysisIsDeclinedAndStored() {
        long old = pullRequest("d1", 3, B);
        pullRequest("d2", 3, C);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(new AnalysisSupersession(runs));
        assertDeclined(r.requestAutomatic(old, false).run(), "SUPERSEDED_BY_NEWER_ANALYSIS");
        assertTrue(sandboxRuns.isEmpty());
        assertTrue(queue.isEmpty());
    }

    @Test
    void aRunQueuedBeforeANewerAnalysisArrivedIsStoppedBeforeItsSandbox() {
        long old = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(new AnalysisSupersession(runs));
        Requested requested = r.requestAutomatic(old, false);
        assertEquals(Start.STARTED, requested.start());
        pullRequest("d2", 3, C); // the pull request moves on while the run waits in the queue
        runQueued();
        TestExecutionRun run = store.find(requested.run().id()).orElseThrow();
        assertDeclined(run, "SUPERSEDED_BY_NEWER_ANALYSIS");
        assertTrue(sandboxRuns.isEmpty(), "no container was started");
        assertTrue(exports.isEmpty(), "the source was not even exported");
        assertEquals(1, run.selected());
        assertEquals(1, run.notRun());
        assertEquals(0, run.executed());
    }

    @Test
    void aRunSupersededWhileItsSourceIsBeingExportedIsStoppedAtTheLastMoment() {
        long old = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(new AnalysisSupersession(runs));
        Requested requested = r.requestAutomatic(old, false);
        duringExport = () -> pullRequest("d2", 3, C);
        runQueued();
        assertEquals(1, exports.size(), "the early check passed and the export ran");
        assertDeclined(store.find(requested.run().id()).orElseThrow(), "SUPERSEDED_BY_NEWER_ANALYSIS");
        assertTrue(sandboxRuns.isEmpty());
    }

    @Test
    void aRunOfTheLatestAnalysisIsNotAffected() {
        pullRequest("d1", 3, B);
        long latest = pullRequest("d2", 3, C);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(new AnalysisSupersession(runs));
        Requested requested = r.requestAutomatic(latest, false);
        assertEquals(Start.STARTED, requested.start());
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.find(requested.run().id()).orElseThrow().status());
        assertEquals(1, sandboxRuns.size());
    }

    @Test
    void aSupersededRunReleasesItsQueueSlot() {
        long old = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(true, 1);
        r.supersededWhen(new AnalysisSupersession(runs));
        assertEquals(Start.STARTED, r.requestAutomatic(old, false).start());
        long newer = pullRequest("d2", 3, C);
        runQueued();
        assertEquals(Start.STARTED, r.requestAutomatic(newer, false).start(), "the single slot is free again");
    }

    @Test
    void aFailingSupersessionCheckDoesNotBlockARunThatPassedEveryOtherRule() {
        long id = pullRequest("d1", 3, B);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(run -> {
            throw new IllegalStateException("db down");
        });
        Requested requested = r.request(id, false);
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.find(requested.run().id()).orElseThrow().status());
    }

    @Test
    void withoutACheckNothingIsEverSuperseded() {
        long old = pullRequest("d1", 3, B);
        pullRequest("d2", 3, C);
        TestExecutionRunner r = runner(true, 2); // the default: no supersession check wired
        Requested requested = r.request(old, false);
        runQueued();
        assertEquals(ExecutionStatus.COMPLETED, store.find(requested.run().id()).orElseThrow().status());
    }

    @Test
    void aManualRequestForASupersededAnalysisIsStillAcceptedAtRequestTimeButStoppedBeforeTheSandbox() {
        long old = pullRequest("d1", 3, B);
        pullRequest("d2", 3, C);
        TestExecutionRunner r = runner(true, 2);
        r.supersededWhen(new AnalysisSupersession(runs));
        Requested requested = r.request(old, false);
        assertEquals(Start.STARTED, requested.start());
        runQueued();
        assertDeclined(store.find(requested.run().id()).orElseThrow(), "SUPERSEDED_BY_NEWER_ANALYSIS");
        assertTrue(sandboxRuns.isEmpty(), "execution only ever runs the analysed commit of the latest analysis");
    }
}
