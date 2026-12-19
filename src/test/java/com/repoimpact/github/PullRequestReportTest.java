package com.repoimpact.github;

import com.repoimpact.git.ChangeType;
import com.repoimpact.git.ChangedMethod;
import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.impact.ImpactedMethod;
import com.repoimpact.model.Confidence;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.StoredReport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole path of the phase: a signed webhook arrives, the commits are fetched from a (local) remote,
 * the diff is mapped to methods, the dependency graph finds what they affect, and the report is stored.
 */
class PullRequestReportTest {

    private static final String SECRET = "s3cret";

    private static final String SERVICE = """
            public class OrderService {
                private final PriceCalculator prices = new PriceCalculator();

                public double total(double amount) {
                    return prices.withTax(amount);
                }

                public double summary(double amount) {
                    return total(amount);
                }
            }
            """;

    private static final String CALCULATOR_V1 = """
            public class PriceCalculator {
                public double withTax(double amount) {
                    return amount * 1.10;
                }

                public double legacyDiscount(double amount) {
                    return amount * 0.9;
                }
            }
            """;

    /** withTax modified, legacyDiscount deleted, withShipping added. */
    private static final String CALCULATOR_V2 = """
            public class PriceCalculator {
                public double withTax(double amount) {
                    return amount * 1.20;
                }

                public double withShipping(double amount) {
                    return amount + 5;
                }
            }
            """;

    private final AnalysisStore store = new InMemoryAnalysisStore();

    private WebhookService service(RemoteFixture remote, Path workspace) {
        RepositoryManager repos = new RepositoryManager(workspace, remote.baseUrl(), "");
        return new WebhookService(SECRET, Set.of(), store, new ImpactJob(repos, store), Runnable::run);
    }

    private static WebhookResult send(WebhookService s, String event, String delivery, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return s.handle(event, delivery, WebhookSignature.sign(SECRET, body), body);
    }

    private static Map<String, ChangeType> changes(StoredReport r) {
        return r.changedMethods().stream().collect(Collectors.toMap(ChangedMethod::methodId, ChangedMethod::type));
    }

    private static Map<String, ImpactedMethod> affected(StoredReport r) {
        return r.affectedMethods().stream().collect(Collectors.toMap(ImpactedMethod::methodId, Function.identity()));
    }

    @Test
    void openedPullRequestProducesAnImpactReport() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            remote.write("PriceCalculator.java", CALCULATOR_V1);
            String base = remote.commit("initial");
            remote.newBranch("feature/pricing");
            remote.write("PriceCalculator.java", CALCULATOR_V2);
            String head = remote.commit("change pricing");
            remote.pullRef(12, head);

            String payload = WebhookPayloadParserTest.pullRequest("opened", 12, base, head);
            WebhookResult result = send(service(remote, ws.dir), "pull_request", "pr-delivery-1", payload);

            assertEquals(Outcome.ACCEPTED, result.outcome());
            StoredReport report = store.report(result.runId()).orElseThrow();
            assertEquals(RunStatus.COMPLETED, report.run().status(), report.run().error());
            assertEquals("acme/shop", report.run().repository());
            assertEquals(Integer.valueOf(12), report.run().prNumber());
            assertEquals(base, report.run().compareBaseSha());
            assertEquals(head, report.run().headSha());

            Map<String, ChangeType> changed = changes(report);
            assertEquals(ChangeType.MODIFIED, changed.get("PriceCalculator#withTax(double)"));
            assertEquals(ChangeType.DELETED, changed.get("PriceCalculator#legacyDiscount(double)"));
            assertEquals(ChangeType.ADDED, changed.get("PriceCalculator#withShipping(double)"));
            assertEquals(3, changed.size(), changed.toString());

            Map<String, ImpactedMethod> affected = affected(report);
            ImpactedMethod direct = affected.get("OrderService#total(double)");
            assertNotNull(direct, affected.keySet().toString());
            assertEquals(ImpactedMethod.Relationship.DIRECT, direct.relationship());
            assertEquals(Confidence.CONFIRMED, direct.confidence());
            ImpactedMethod indirect = affected.get("OrderService#summary(double)");
            assertNotNull(indirect, affected.keySet().toString());
            assertEquals(ImpactedMethod.Relationship.INDIRECT, indirect.relationship());
            assertEquals(2, indirect.distance());
            assertFalse(affected.containsKey("PriceCalculator#withTax(double)"), "changed methods are not 'affected'");
            assertEquals(changed.size(), report.run().changedMethods());
            assertEquals(affected.size(), report.run().affectedMethods());
        }
    }

    @Test
    void synchronizeUsesTheNewHeadAndAFreshRun() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            remote.write("PriceCalculator.java", CALCULATOR_V1);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("PriceCalculator.java", CALCULATOR_V1.replace("1.10", "1.15"));
            String head1 = remote.commit("first push");
            WebhookService s = service(remote, ws.dir);
            long run1 = send(s, "pull_request", "d1", WebhookPayloadParserTest.pullRequest("opened", 4, base, head1)).runId();

            remote.write("OrderService.java", SERVICE.replace("return total(amount);", "return total(amount) + 1;"));
            String head2 = remote.commit("second push");
            long run2 = send(s, "pull_request", "d2", WebhookPayloadParserTest.pullRequest("synchronize", 4, base, head2)).runId();

            StoredReport first = store.report(run1).orElseThrow();
            StoredReport second = store.report(run2).orElseThrow();
            assertEquals(head1, first.run().headSha());
            assertEquals(head2, second.run().headSha());
            assertEquals(Set.of("PriceCalculator#withTax(double)"), changes(first).keySet());
            assertEquals(Set.of("PriceCalculator#withTax(double)", "OrderService#summary(double)"), changes(second).keySet());
            assertEquals(RunStatus.COMPLETED, second.run().status(), second.run().error());
        }
    }

    @Test
    void pushIsReportedFromBeforeToAfter() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            remote.write("PriceCalculator.java", CALCULATOR_V1);
            String before = remote.commit("initial");
            remote.write("PriceCalculator.java", CALCULATOR_V2);
            String after = remote.commit("pricing");

            String payload = WebhookPayloadParserTest.push("refs/heads/main", before, after, false)
                    .replace("\"acme/shop\"", "\"acme/shop\"");
            WebhookResult result = send(service(remote, ws.dir), "push", "push-1", payload);

            StoredReport report = store.report(result.runId()).orElseThrow();
            assertEquals(RunStatus.COMPLETED, report.run().status(), report.run().error());
            assertEquals(before, report.run().compareBaseSha());
            assertEquals(3, report.changedMethods().size());
            assertTrue(affected(report).containsKey("OrderService#total(double)"));
        }
    }

    @Test
    void methodsMovedByMergingMainAreNotBlamedOnThePullRequest() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            remote.write("PriceCalculator.java", CALCULATOR_V1);
            String fork = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("OrderService.java", SERVICE.replace("return total(amount);", "return total(amount) * 2;"));
            String head = remote.commit("feature change");
            remote.checkout("main");
            remote.write("PriceCalculator.java", CALCULATOR_V2);
            String mainTip = remote.commit("unrelated change on main");

            WebhookResult result = send(service(remote, ws.dir), "pull_request", "d1",
                    WebhookPayloadParserTest.pullRequest("opened", 8, mainTip, head));

            StoredReport report = store.report(result.runId()).orElseThrow();
            assertEquals(RunStatus.COMPLETED, report.run().status(), report.run().error());
            assertEquals(fork, report.run().compareBaseSha());
            assertEquals(Set.of("OrderService#summary(double)"), changes(report).keySet());
        }
    }

    @Test
    void unreachableCommitsMakeTheRunFailWithAReason() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            String head = remote.commit("initial");

            String payload = WebhookPayloadParserTest.pullRequest("opened", 1, "e".repeat(40), head);
            WebhookResult result = send(service(remote, ws.dir), "pull_request", "d1", payload);

            assertEquals(Outcome.ACCEPTED, result.outcome(), "GitHub still gets its answer; the failure is recorded");
            var run = store.find(result.runId()).orElseThrow();
            assertEquals(RunStatus.FAILED, run.status());
            assertTrue(run.error().contains("base commit"), run.error());
        }
    }

    @Test
    void redeliveryAfterAnOutageCompletesTheSameRun() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); TempDir ws = new TempDir()) {
            remote.write("OrderService.java", SERVICE);
            remote.write("PriceCalculator.java", CALCULATOR_V1);
            String base = remote.commit("initial");
            remote.newBranch("feature");
            remote.write("PriceCalculator.java", CALCULATOR_V2);
            String head = remote.commit("change");
            remote.pullRef(3, head);
            WebhookService s = service(remote, ws.dir);
            String payload = WebhookPayloadParserTest.pullRequest("opened", 3, base, head);

            // GitHub is unreachable when the first delivery arrives...
            Path hidden = remote.root.resolve("acme-hidden");
            Files.move(remote.root.resolve("acme"), hidden);
            long id = send(s, "pull_request", "outage", payload).runId();
            assertEquals(RunStatus.FAILED, store.find(id).orElseThrow().status());

            // ...and GitHub's redelivery after it is back completes the same run.
            Files.move(hidden, remote.root.resolve("acme"));
            WebhookResult retry = send(s, "pull_request", "outage", payload);

            assertEquals(Outcome.ACCEPTED, retry.outcome());
            assertEquals(Long.valueOf(id), retry.runId());
            assertEquals(RunStatus.COMPLETED, store.find(id).orElseThrow().status(), store.find(id).orElseThrow().error());
            assertEquals(3, store.report(id).orElseThrow().changedMethods().size());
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
