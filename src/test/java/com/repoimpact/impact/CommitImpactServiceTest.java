package com.repoimpact.impact;

import com.repoimpact.git.ChangeType;
import com.repoimpact.impact.ImpactedMethod.Relationship;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End to end: scripted commits in a real git repository, from diff to impact report. */
class CommitImpactServiceTest {

    private static final String PAYMENT_V1 = """
            public class PaymentService {
                public double calculateTotal() {
                    return 100;
                }

                public double applyDiscount(double amount) {
                    return amount * 0.9;
                }
            }
            """;

    private static final String PAYMENT_V2 = """
            public class PaymentService {
                public double calculateTotal() {
                    return 100 + calculateTax(100);
                }

                public double calculateTax(double amount) {
                    return amount * 0.18;
                }
            }
            """;

    private static final String ORDER = """
            public class OrderService {
                public void placeOrder() {
                    PaymentService payment = new PaymentService();
                    payment.calculateTotal();
                }
            }
            """;

    private static final String INVOICE = """
            public class InvoiceService {
                public void generateInvoice() {
                    PaymentService payment = new PaymentService();
                    payment.applyDiscount(payment.calculateTotal());
                }
            }
            """;

    private static final String REPORT = """
            public class ReportService {
                private InvoiceService invoiceService;

                public void monthlyReport() {
                    invoiceService.generateInvoice();
                }
            }
            """;

    private static final String USER = """
            public class UserService {
                public String getUser() {
                    return "user";
                }
            }
            """;

    @Test
    void reportsChangedMethodsAndTheMethodsTheyAffect() throws Exception {
        try (TempRepo repo = new TempRepo()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            repo.write("OrderService.java", ORDER);
            repo.write("InvoiceService.java", INVOICE);
            repo.write("ReportService.java", REPORT);
            repo.write("UserService.java", USER);
            String c1 = repo.commit("first");

            repo.write("PaymentService.java", PAYMENT_V2); // calculateTotal modified, applyDiscount deleted, calculateTax added
            String c2 = repo.commit("second");

            CommitImpact result = new CommitImpactService().analyze(repo.dir, c1, c2);

            Map<String, ChangeType> changed = result.changes().methods().stream()
                    .collect(Collectors.toMap(m -> m.methodId(), m -> m.type()));
            assertEquals(Map.of(
                    "PaymentService#calculateTotal()", ChangeType.MODIFIED,
                    "PaymentService#applyDiscount(double)", ChangeType.DELETED,
                    "PaymentService#calculateTax(double)", ChangeType.ADDED), changed);

            Map<String, ImpactedMethod> impacted = result.impacted().stream()
                    .collect(Collectors.toMap(ImpactedMethod::methodId, m -> m));
            assertEquals(Set.of("OrderService#placeOrder()", "InvoiceService#generateInvoice()",
                    "ReportService#monthlyReport()"), impacted.keySet());
            assertEquals(Relationship.DIRECT, impacted.get("OrderService#placeOrder()").relationship());
            assertEquals(Relationship.DIRECT, impacted.get("InvoiceService#generateInvoice()").relationship());
            assertEquals(Relationship.INDIRECT, impacted.get("ReportService#monthlyReport()").relationship());
            assertTrue(impacted.values().stream().allMatch(m -> m.confidence() == Confidence.CONFIRMED));
            assertTrue(!impacted.containsKey("UserService#getUser()"));
        }
    }

    @Test
    void theReportIncludesHowTheDependencyGraphChanged() throws Exception {
        try (TempRepo repo = new TempRepo()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            repo.write("InvoiceService.java", INVOICE);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V2);
            String c2 = repo.commit("second");

            var graph = new CommitImpactService().analyze(repo.dir, c1, c2).graphChanges();

            assertEquals(Set.of("PaymentService#calculateTax(double)"),
                    graph.addedNodes().stream().map(n -> n.id()).collect(Collectors.toSet()));
            assertEquals(Set.of("PaymentService#applyDiscount(double)"),
                    graph.removedNodes().stream().map(n -> n.id()).collect(Collectors.toSet()));
            // the base commit knew that generateInvoice() called applyDiscount(); the head commit cannot
            assertTrue(graph.removedEdges().stream().anyMatch(e -> e.callerId().equals("InvoiceService#generateInvoice()")
                    && e.calleeId().equals("PaymentService#applyDiscount(double)")));
            assertTrue(graph.addedEdges().stream().anyMatch(e -> e.callerId().equals("PaymentService#calculateTotal()")
                    && e.calleeId().equals("PaymentService#calculateTax(double)")));
        }
    }

    @Test
    void aCommentOnlyChangeAffectsNothing() throws Exception {
        try (TempRepo repo = new TempRepo()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            repo.write("OrderService.java", ORDER);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V1.replace("return 100;", "// flat price for now\n        return 100;"));
            String c2 = repo.commit("second");

            CommitImpact result = new CommitImpactService().analyze(repo.dir, c1, c2);

            assertTrue(result.changes().methods().isEmpty());
            assertTrue(result.impacted().isEmpty());
        }
    }

    /** Minimal temporary git repository so this test does not depend on the git test fixture package. */
    private static final class TempRepo implements AutoCloseable {
        final Path dir;

        TempRepo() throws IOException {
            dir = Files.createTempDirectory("repoimpact-e2e-");
            git("init", "-q");
            git("config", "user.email", "test@example.com");
            git("config", "user.name", "Test");
            git("config", "commit.gpgsign", "false");
        }

        void write(String name, String content) throws IOException {
            Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
        }

        String commit(String message) throws IOException {
            git("add", "-A");
            git("commit", "-q", "-m", message);
            return git("rev-parse", "HEAD").strip();
        }

        private String git(String... args) throws IOException {
            return com.repoimpact.git.Git.run(dir, java.util.List.of(args));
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
