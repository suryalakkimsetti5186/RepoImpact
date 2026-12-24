package com.repoimpact.github;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.tia.TestImpactAnalyzer;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.workflow.FailureClassifier;
import com.repoimpact.workflow.LeaseKeeper;
import com.repoimpact.workflow.RetryCoordinator;
import com.repoimpact.workflow.RetryDispatcher;
import com.repoimpact.workflow.RetryPolicy;
import com.repoimpact.workflow.RetrySettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Test impact analysis with retries, on a real git repository and in-memory stores. */
class TestImpactRetryTest {

    private static final String SECRET = "s3cret";
    private static final String SERVICE = "package shop;\npublic class PaymentService {\n    public void pay() {\n    }\n}\n";
    private static final String TEST = "package shop;\nimport org.junit.jupiter.api.Test;\nclass PaymentServiceTest {\n"
            + "    @Test void pays() {\n        new PaymentService().pay();\n    }\n}\n";

    @TempDir
    Path workspace;

    private final Hand clock = new Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore(clock, new InMemoryWorkflowHistory(), leases);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryRetryStore retries = new InMemoryRetryStore(clock, leases);
    private final RetrySettings settings = RetrySettings.parse("true", "3", "30", "600", "2.0", "0", "false", "15", "300");
    private final RetryCoordinator coordinator = new RetryCoordinator(retries, new RetryPolicy(settings, () -> 0), new FailureClassifier());
    private final LeaseKeeper keeper = new LeaseKeeper(leases, "node-a", Duration.ofSeconds(120), Duration.ofSeconds(30));
    private final AtomicInteger attempts = new AtomicInteger();
    private TestImpactRunner runner;

    private long setUp(RemoteFixture remote, int failFirst, boolean permanent) throws IOException {
        remote.write("src/main/java/shop/PaymentService.java", SERVICE);
        remote.write("src/test/java/shop/PaymentServiceTest.java", TEST);
        String base = remote.commit("initial");
        remote.newBranch("feature");
        remote.write("src/main/java/shop/PaymentService.java", SERVICE.replace("pay() {\n", "pay() {\n        System.out.println(1);\n"));
        String head = remote.commit("change");
        remote.pullRef(5, head);

        RepositoryManager repos = new RepositoryManager(workspace, remote.baseUrl(), "");
        runner = new TestImpactRunner(runs, tia, repos, Runnable::run, (dir, changed, impacted) -> {
            if (attempts.incrementAndGet() <= failFirst) {
                if (permanent) {
                    throw new IllegalArgumentException("bad input");
                }
                throw new java.io.UncheckedIOException(new SocketTimeoutException("timed out"));
            }
            return new TestImpactAnalyzer().analyze(dir, changed, impacted);
        });
        runner.setLeases(keeper);
        runner.setRetries(coordinator);
        ImpactJob job = new ImpactJob(repos, runs);
        job.setLeases(keeper);
        job.setAfterAnalysis(runner::afterAnalysis);
        WebhookService service = new WebhookService(SECRET, Set.of(), runs, job, Runnable::run);
        byte[] body = WebhookPayloadParserTest.pullRequest("opened", 5, base, head).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return service.handle("pull_request", "d1", WebhookSignature.sign(SECRET, body), body).runId();
    }

    private RetryDispatcher dispatcher() {
        return new RetryDispatcher(retries, runs, run -> { }, runner::recompute, id -> null, null, settings);
    }

    private RetryRecord row(long id) {
        return retries.find(RetryKind.TEST_IMPACT, id).orElseThrow();
    }

    @Test
    void aTransientFailureOfTheTestImpactAnalysisIsRetriedAndTheReportIsStored() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            long id = setUp(remote, 1, false);
            assertEquals(RunStatus.COMPLETED, runs.find(id).orElseThrow().status(), "the Phase 4 report is unaffected");
            assertEquals(TiaStatus.FAILED, tia.findRun(id).orElseThrow().status());
            assertTrue(tia.findRun(id).orElseThrow().error().contains("[TRANSIENT, attempt 1 of 3, retry in 30s]"));
            assertEquals(RetryState.SCHEDULED, row(id).state());

            assertEquals(0, dispatcher().dispatchDue().total(), "not before the backoff has passed");
            clock.advance(Duration.ofMinutes(11));
            assertEquals(1, dispatcher().dispatchDue().dispatched());
            assertEquals(TiaStatus.COMPLETED, tia.findRun(id).orElseThrow().status());
            assertEquals(RetryState.SUCCEEDED, row(id).state());
            assertEquals(2, attempts.get());
            clock.advance(Duration.ofMinutes(11));
            assertEquals(0, dispatcher().dispatchDue().total());
            assertEquals(2, attempts.get(), "a finished retry is never repeated");
        }
    }

    @Test
    void aPermanentFailureOfTheTestImpactAnalysisIsNotRetried() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            long id = setUp(remote, 1, true);
            assertEquals(RetryState.NOT_RETRYABLE, row(id).state());
            clock.advance(Duration.ofHours(1));
            assertEquals(0, dispatcher().dispatchDue().total());
            assertEquals(1, attempts.get());
        }
    }

    @Test
    void theTestImpactRetriesStopAtTheMaximum() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            long id = setUp(remote, 99, false);
            for (int i = 0; i < 2; i++) {
                clock.advance(Duration.ofMinutes(11));
                assertEquals(1, dispatcher().dispatchDue().dispatched());
            }
            assertEquals(RetryState.EXHAUSTED, row(id).state());
            assertEquals(3, attempts.get());
            assertEquals(TiaStatus.FAILED, tia.findRun(id).orElseThrow().status());
            clock.advance(Duration.ofHours(2));
            assertEquals(0, dispatcher().dispatchDue().total());
            assertEquals(3, attempts.get());
        }
    }

    @Test
    void aTestImpactRetryDoesNotRunWhileAnotherInstanceHoldsTheLease() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            long id = setUp(remote, 1, false);
            new LeaseKeeper(leases, "node-b", Duration.ofMinutes(30), Duration.ofSeconds(30))
                    .acquire(com.repoimpact.store.LeaseKeys.testImpact(id)).orElseThrow();
            clock.advance(Duration.ofMinutes(11));
            dispatcher().dispatchDue();
            assertEquals(1, attempts.get(), "the lease holder owns the computation; the retry did not run beside it");
        }
    }
}
