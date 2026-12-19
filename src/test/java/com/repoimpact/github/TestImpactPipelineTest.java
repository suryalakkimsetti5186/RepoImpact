package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestImpactStore;
import com.repoimpact.store.TiaStatus;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactRunner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 4 and Phase 5 together: a signed pull-request webhook leads to a stored impact report and, from the
 * exact head commit, a stored test recommendation.
 */
class TestImpactPipelineTest {

    private static final String SECRET = "s3cret";

    private static final String REPO = """
            package shop;
            public class PaymentRepository {
                public void save(String id) {
                }
                public void delete(String id) {
                }
            }
            """;
    private static final String SERVICE = """
            package shop;
            public class PaymentService {
                private final PaymentRepository repo = new PaymentRepository();
                public void processPayment(String id) {
                    repo.save(id);
                }
                public void refund(String id) {
                    repo.delete(id);
                }
            }
            """;
    private static final String SERVICE_TEST = """
            package shop;
            import org.junit.jupiter.api.Test;
            class PaymentServiceTest {
                @Test void processPayment() {
                    new PaymentService().processPayment("1");
                }
                @Test void refund() {
                    new PaymentService().refund("1");
                }
            }
            """;
    private static final String UNRELATED_TEST = """
            package shop;
            import org.junit.jupiter.api.Test;
            class ReportTest {
                @Test void prints() {
                    new Report().print();
                }
            }
            """;
    private static final String REPORT = "package shop;\npublic class Report {\n    public void print() {\n    }\n}\n";

    private final AnalysisStore runs = new InMemoryAnalysisStore();
    private final TestImpactStore tia = new InMemoryTestImpactStore();

    private WebhookService service(RemoteFixture remote, Path workspace, TestImpactRunner.HeadAnalysis analysis) {
        RepositoryManager repos = new RepositoryManager(workspace, remote.baseUrl(), "");
        TestImpactRunner runner = analysis == null
                ? new TestImpactRunner(runs, tia, repos, Runnable::run)
                : new TestImpactRunner(runs, tia, repos, Runnable::run, analysis);
        ImpactJob job = new ImpactJob(repos, runs);
        job.setAfterAnalysis(runner::afterAnalysis);
        return new WebhookService(SECRET, Set.of(), runs, job, Runnable::run);
    }

    private static WebhookResult send(WebhookService s, String delivery, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return s.handle("pull_request", delivery, WebhookSignature.sign(SECRET, body), body);
    }

    private static Set<String> selected(TestImpactReport r) {
        return r.impacts().stream().filter(i -> i.recommendation() == Recommendation.SELECTED)
                .map(TestImpact::testId).collect(Collectors.toSet());
    }

    private static void seed(RemoteFixture remote) throws IOException {
        remote.write("src/main/java/shop/PaymentRepository.java", REPO);
        remote.write("src/main/java/shop/PaymentService.java", SERVICE);
        remote.write("src/main/java/shop/Report.java", REPORT);
        remote.write("src/test/java/shop/PaymentServiceTest.java", SERVICE_TEST);
        remote.write("src/test/java/shop/ReportTest.java", UNRELATED_TEST);
    }

    @Test
    void aPullRequestProducesATestRecommendationAlongsideTheImpactReport() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            seed(remote);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("src/main/java/shop/PaymentRepository.java", REPO.replace("public void save(String id) {\n    }",
                    "public void save(String id) {\n        System.out.println(id);\n    }"));
            String head = remote.commit("change save");
            remote.pullRef(5, head);

            WebhookResult r = send(service(remote, ws.dir, null), "d1",
                    WebhookPayloadParserTest.pullRequest("opened", 5, base, head));

            assertEquals(Outcome.ACCEPTED, r.outcome());
            assertEquals(RunStatus.COMPLETED, runs.find(r.runId()).orElseThrow().status());
            assertEquals(TiaStatus.COMPLETED, tia.findRun(r.runId()).orElseThrow().status(), tia.findRun(r.runId()).orElseThrow().error());
            assertEquals(head, tia.findRun(r.runId()).orElseThrow().headSha());
            TestImpactReport report = tia.report(r.runId()).orElseThrow();
            assertEquals(Set.of("shop.PaymentServiceTest#processPayment()"), selected(report));
            TestImpact i = report.impacts().stream().filter(x -> x.testId().equals("shop.PaymentServiceTest#processPayment()")).findFirst().orElseThrow();
            assertEquals(TestConfidence.HIGH, i.confidence());
            assertEquals(3, report.tests().size());
            assertTrue(report.impacts().stream().noneMatch(x -> x.testId().startsWith("shop.ReportTest")));
        }
    }

    @Test
    void recomputingAnalysesTheRunsOwnHeadEvenAfterTheBranchMovedOn() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            seed(remote);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("src/main/java/shop/PaymentRepository.java", REPO.replace("save(String id) {\n    }", "save(String id) {\n        id.length();\n    }"));
            String head = remote.commit("change save");
            RepositoryManager repos = new RepositoryManager(ws.dir, remote.baseUrl(), "");
            TestImpactRunner runner = new TestImpactRunner(runs, tia, repos, Runnable::run);
            ImpactJob job = new ImpactJob(repos, runs);
            job.setAfterAnalysis(runner::afterAnalysis);
            WebhookService s = new WebhookService(SECRET, Set.of(), runs, job, Runnable::run);
            long id = send(s, "d1", WebhookPayloadParserTest.pullRequest("opened", 6, base, head)).runId();
            int testsAtHead = tia.report(id).orElseThrow().tests().size();

            // the branch moves on: a new test class appears after the commit that was analysed
            remote.write("src/test/java/shop/LaterTest.java", "package shop;\nimport org.junit.jupiter.api.Test;\nclass LaterTest {\n    @Test void added() {\n        new PaymentRepository().save(\"1\");\n    }\n}\n");
            remote.commit("a later commit");

            assertEquals(TestImpactRunner.Start.STARTED, runner.recompute(id));

            TestImpactReport again = tia.report(id).orElseThrow();
            assertEquals(testsAtHead, again.tests().size(), "the later commit must not leak into the analysis of this run");
            assertTrue(again.tests().stream().noneMatch(t -> t.className().equals("shop.LaterTest")));
            assertEquals(head, tia.findRun(id).orElseThrow().headSha());
        }
    }

    @Test
    void aFailingTestImpactAnalysisDoesNotFailThePhase4Run() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            seed(remote);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("src/main/java/shop/PaymentRepository.java", REPO.replace("save(String id) {\n    }", "save(String id) {\n        id.length();\n    }"));
            String head = remote.commit("change");
            TestImpactRunner.HeadAnalysis boom = (dir, changed, impacted) -> {
                throw new IllegalStateException("analysis blew up");
            };

            WebhookResult r = send(service(remote, ws.dir, boom), "d1", WebhookPayloadParserTest.pullRequest("opened", 7, base, head));

            assertEquals(RunStatus.COMPLETED, runs.find(r.runId()).orElseThrow().status());
            assertEquals(TiaStatus.FAILED, tia.findRun(r.runId()).orElseThrow().status());
            assertTrue(tia.findRun(r.runId()).orElseThrow().error().contains("analysis blew up"));
        }
    }

    @Test
    void duplicateRecomputeRequestsStartOnlyOneAnalysis() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            seed(remote);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("src/main/java/shop/PaymentRepository.java", REPO.replace("save(String id) {\n    }", "save(String id) {\n        id.length();\n    }"));
            String head = remote.commit("change");
            List<Runnable> queued = new ArrayList<>();
            List<Integer> analyses = new ArrayList<>();
            Executor capture = queued::add;
            RepositoryManager repos = new RepositoryManager(ws.dir, remote.baseUrl(), "");
            TestImpactRunner runner = new TestImpactRunner(runs, tia, repos, capture, (dir, changed, impacted) -> {
                analyses.add(1);
                return new TestImpactAnalyzerHolder().analyze(dir, changed, impacted);
            });
            ImpactJob job = new ImpactJob(repos, runs);
            WebhookService s = new WebhookService(SECRET, Set.of(), runs, job, Runnable::run);
            long id = send(s, "d1", WebhookPayloadParserTest.pullRequest("opened", 8, base, head)).runId();
            assertEquals(RunStatus.COMPLETED, runs.find(id).orElseThrow().status());

            assertEquals(TestImpactRunner.Start.STARTED, runner.recompute(id));
            assertEquals(TestImpactRunner.Start.ALREADY_RUNNING, runner.recompute(id));
            assertEquals(TestImpactRunner.Start.ALREADY_RUNNING, runner.recompute(id));
            assertEquals(1, queued.size());

            queued.get(0).run();
            assertEquals(1, analyses.size());
            assertEquals(TiaStatus.COMPLETED, tia.findRun(id).orElseThrow().status());

            assertEquals(TestImpactRunner.Start.STARTED, runner.recompute(id), "once finished, a new request is allowed");
            assertEquals(2, queued.size());
        }
    }

    @Test
    void recomputeRefusesUnknownAndUnfinishedRunsAndAFullQueue() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            RepositoryManager repos = new RepositoryManager(ws.dir, remote.baseUrl(), "");
            Executor full = r -> {
                throw new RejectedExecutionException("full");
            };
            TestImpactRunner runner = new TestImpactRunner(runs, tia, repos, full);
            assertEquals(TestImpactRunner.Start.NOT_FOUND, runner.recompute(999));

            long pending = runs.accept(com.repoimpact.store.RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop",
                    "main", null, "a".repeat(40), null, null, "pending"))).runId();
            assertEquals(TestImpactRunner.Start.NOT_READY, runner.recompute(pending));

            runs.complete(pending, new com.repoimpact.impact.CommitImpact(
                    new com.repoimpact.git.ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
            assertEquals(TestImpactRunner.Start.BUSY, runner.recompute(pending));
            assertEquals(TestImpactRunner.Start.BUSY, runner.recompute(pending), "a rejected request must not leave the run marked as running");
        }
    }

    /** Real analysis, as the default runner uses it. */
    private static final class TestImpactAnalyzerHolder {
        TestImpactReport analyze(Path dir, java.util.Collection<com.repoimpact.git.ChangedMethod> changed,
                                 java.util.Collection<com.repoimpact.impact.ImpactedMethod> impacted) throws IOException {
            return new com.repoimpact.tia.TestImpactAnalyzer().analyze(dir, changed, impacted);
        }
    }

    private static final class TempDir implements AutoCloseable {
        final Path dir;

        TempDir() throws IOException {
            dir = Files.createTempDirectory("repoimpact-ws-");
        }

        @Override
        public void close() throws IOException {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
