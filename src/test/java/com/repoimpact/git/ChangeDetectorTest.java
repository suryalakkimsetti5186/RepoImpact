package com.repoimpact.git;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeDetectorTest {

    static final String PAYMENT_V1 = """
            public class PaymentService {
                private double price = 100;
                private int quantity = 2;

                public double calculateTotal() {
                    double subtotal = price * quantity;
                    return subtotal;
                }

                public double applyDiscount(double amount) {
                    return amount * 0.9;
                }
            }
            """;

    static final String PAYMENT_V2 = """
            public class PaymentService {
                private double price = 120;
                private int quantity = 2;

                public double calculateTotal() {
                    double subtotal = price * quantity;
                    return subtotal + calculateTax(subtotal);
                }

                public double calculateTax(double amount) {
                    return amount * 0.18;
                }
            }
            """;

    static final String ORDER_V1 = """
            public class OrderService {
                public void placeOrder() {
                    PaymentService payment = new PaymentService();
                    payment.calculateTotal();
                }
            }
            """;

    static final String ORDER_V2_COMMENT_ONLY = """
            public class OrderService {
                public void placeOrder() {
                    // charge the customer
                    PaymentService payment = new PaymentService();
                    payment.calculateTotal();
                }
            }
            """;

    private static Map<String, ChangeType> byId(ChangeSet cs) {
        return cs.methods().stream().collect(Collectors.toMap(ChangedMethod::methodId, ChangedMethod::type));
    }

    @Test
    void detectsModifiedAddedAndDeletedMethodsAcrossFiles() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            repo.write("OrderService.java", ORDER_V1);
            repo.write("Old.java", "public class Old {\n    public void legacy() {\n    }\n}\n");
            String c1 = repo.commit("first");

            repo.write("PaymentService.java", PAYMENT_V2);
            repo.write("OrderService.java", ORDER_V2_COMMENT_ONLY);
            repo.write("Refund.java", "public class Refund {\n    public void refund() {\n    }\n}\n");
            repo.delete("Old.java");
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(Map.of(
                    "PaymentService#calculateTotal()", ChangeType.MODIFIED,
                    "PaymentService#calculateTax(double)", ChangeType.ADDED,
                    "PaymentService#applyDiscount(double)", ChangeType.DELETED,
                    "Refund#refund()", ChangeType.ADDED,
                    "Old#legacy()", ChangeType.DELETED), byId(cs));
            assertTrue(cs.warnings().isEmpty(), "warnings: " + cs.warnings());
        }
    }

    @Test
    void aOneLineEditInsideALongMethodMarksThatMethodOnce() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V1.replace("return subtotal;", "return subtotal * 1.1;"));
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(1, cs.methods().size());
            ChangedMethod m = cs.methods().get(0);
            assertEquals("PaymentService#calculateTotal()", m.methodId());
            assertEquals(ChangeType.MODIFIED, m.type());
            assertEquals(5, m.startLine());
            assertEquals(8, m.endLine());
        }
    }

    @Test
    void commentAndFormattingOnlyEditsAreNotReportedAsChanges() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("OrderService.java", ORDER_V1);
            String c1 = repo.commit("first");
            repo.write("OrderService.java", ORDER_V2_COMMENT_ONLY.replace("payment.calculateTotal();", "payment.calculateTotal( );"));
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertTrue(cs.methods().isEmpty(), "unexpected: " + cs.methods());
        }
    }

    @Test
    void changingParameterTypesIsADeleteAndAnAdd() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V1.replace("applyDiscount(double amount)", "applyDiscount(double amount, int percent)"));
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(Map.of(
                    "PaymentService#applyDiscount(double)", ChangeType.DELETED,
                    "PaymentService#applyDiscount(double,int)", ChangeType.ADDED), byId(cs));
        }
    }

    @Test
    void reportsChangesOutsideMethods() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V1.replace("price = 100", "price = 120"));
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertTrue(cs.methods().isEmpty());
            assertEquals(java.util.List.of(new NonMethodChange("PaymentService.java", 2, 2)), cs.nonMethodChanges());
        }
    }

    @Test
    void aDeletedFieldIsReportedFromTheOldFile() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("PaymentService.java", PAYMENT_V1);
            String c1 = repo.commit("first");
            repo.write("PaymentService.java", PAYMENT_V1.replace("    private int quantity = 2;\n", ""));
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(java.util.List.of(new NonMethodChange("PaymentService.java", 3, 3)), cs.nonMethodChanges());
        }
    }

    @Test
    void nonJavaFilesAreListedButNotAnalysed() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("README.md", "one\n");
            String c1 = repo.commit("first");
            repo.write("README.md", "two\n");
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(java.util.List.of("README.md"), cs.changedFiles());
            assertTrue(cs.methods().isEmpty());
        }
    }

    @Test
    void aFileThatDoesNotParseProducesAWarningInsteadOfFailing() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("Broken.java", "public class Broken {\n    void a() {}\n}\n");
            String c1 = repo.commit("first");
            repo.write("Broken.java", "public class Broken {\n    void a() {\n}\n");
            String c2 = repo.commit("second");

            ChangeSet cs = new ChangeDetector().detect(repo.dir, c1, c2);

            assertEquals(1, cs.warnings().size());
            assertTrue(cs.warnings().get(0).contains("Broken.java"));
        }
    }

    @Test
    void anUnknownRevisionFailsClearly() throws Exception {
        try (GitFixture repo = new GitFixture()) {
            repo.write("A.java", "public class A {}\n");
            String c1 = repo.commit("first");
            boolean threw = false;
            try {
                new ChangeDetector().detect(repo.dir, c1, "no-such-branch");
            } catch (GitException e) {
                threw = true;
            }
            assertTrue(threw);
        }
    }
}
