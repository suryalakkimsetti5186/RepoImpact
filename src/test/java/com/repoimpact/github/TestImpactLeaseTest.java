package com.repoimpact.github;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.InMemoryWorkflowHistory;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.RunStatus;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactRunner;
import com.repoimpact.workflow.LeaseKeeper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The test impact worker under leases (real git repository, in-memory stores). */
class TestImpactLeaseTest {

    private static final String SECRET = "s3cret";
    private static final String SERVICE = "package shop;\npublic class PaymentService {\n    public void pay() {\n    }\n}\n";
    private static final String TEST = "package shop;\nimport org.junit.jupiter.api.Test;\nclass PaymentServiceTest {\n"
            + "    @Test void pays() {\n        new PaymentService().pay();\n    }\n}\n";

    @TempDir
    Path workspace;

    private final InMemoryLeaseStore leases = new InMemoryLeaseStore();
    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore(Clock.systemUTC(), new InMemoryWorkflowHistory(), leases);
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final LeaseKeeper keeper = new LeaseKeeper(leases, "node-a", Duration.ofSeconds(120), Duration.ofSeconds(30));

    private WebhookResult run(RemoteFixture remote, TestImpactRunner.HeadAnalysis analysis) throws IOException {
        remote.write("src/main/java/shop/PaymentService.java", SERVICE);
        remote.write("src/test/java/shop/PaymentServiceTest.java", TEST);
        String base = remote.commit("initial");
        remote.newBranch("feature");
        remote.write("src/main/java/shop/PaymentService.java", SERVICE.replace("pay() {\n", "pay() {\n        System.out.println(1);\n"));
        String head = remote.commit("change");
        remote.pullRef(5, head);

        RepositoryManager repos = new RepositoryManager(workspace, remote.baseUrl(), "");
        TestImpactRunner runner = new TestImpactRunner(runs, tia, repos, Runnable::run, analysis);
        runner.setLeases(keeper);
        ImpactJob job = new ImpactJob(repos, runs);
        job.setLeases(keeper);
        job.setAfterAnalysis(runner::afterAnalysis);
        WebhookService service = new WebhookService(SECRET, Set.of(), runs, job, Runnable::run);
        byte[] body = WebhookPayloadParserTest.pullRequest("opened", 5, base, head).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return service.handle("pull_request", "d1", WebhookSignature.sign(SECRET, body), body);
    }

    @Test
    void theTestImpactAnalysisHoldsItsLeaseWhileItWorksAndReleasesItAfterwards() throws IOException {
        AtomicBoolean heldWhileAnalysing = new AtomicBoolean();
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            WebhookResult r = run(remote, (dir, changed, impacted) -> {
                heldWhileAnalysing.set(leases.find(LeaseKeys.testImpact(1)).filter(i -> !i.expired()).isPresent());
                return new com.repoimpact.tia.TestImpactAnalyzer().analyze(dir, changed, impacted);
            });
            assertEquals(RunStatus.COMPLETED, runs.find(r.runId()).orElseThrow().status());
            assertEquals(1L, (long) r.runId(), "the lease key used in the analysis lambda is that of the first run");
            assertTrue(heldWhileAnalysing.get());
            assertTrue(leases.find(LeaseKeys.testImpact(r.runId())).isEmpty());
            assertTrue(leases.find(LeaseKeys.analysis(r.runId())).isEmpty());
            TestImpactReport report = tia.report(r.runId()).orElseThrow();
            assertFalse(report.tests().isEmpty());
        }
    }

    @Test
    void aTestImpactAnalysisAnotherInstanceIsAlreadyComputingIsNotComputedTwice() throws IOException {
        new LeaseKeeper(leases, "node-b", Duration.ofSeconds(120), Duration.ofSeconds(30)).acquire(LeaseKeys.testImpact(1)).orElseThrow();
        AtomicInteger analysed = new AtomicInteger();
        try (RemoteFixture remote = new RemoteFixture("acme", "shop")) {
            WebhookResult r = run(remote, (dir, changed, impacted) -> {
                analysed.incrementAndGet();
                return new com.repoimpact.tia.TestImpactAnalyzer().analyze(dir, changed, impacted);
            });
            assertEquals(RunStatus.COMPLETED, runs.find(r.runId()).orElseThrow().status(), "the Phase 4 report is unaffected");
            assertEquals(0, analysed.get());
            assertTrue(tia.findRun(r.runId()).isEmpty());
        }
    }
}
