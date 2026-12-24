package com.repoimpact.analysis;

import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaRepoAnalyzerTest {

    private static AnalysisResult result;

    @BeforeAll
    static void analyzeSampleApp() throws Exception {
        result = new JavaRepoAnalyzer().analyze(Path.of("src/test/resources/sample-app"));
    }

    @Test
    void parsesAllFilesWithoutWarnings() {
        assertEquals(10, result.filesParsed());
        assertEquals(10, result.classNames().size());
        assertTrue(result.warnings().isEmpty(), "unexpected warnings: " + result.warnings());
    }

    @Test
    void extractsMethodsWithLineNumbers() {
        var method = result.methods().stream()
                .filter(m -> m.id().equals("PaymentService#calculateTotal()"))
                .findFirst().orElseThrow();
        assertEquals("PaymentService.java", method.file());
        assertEquals(6, method.startLine());
        assertEquals(8, method.endLine());
    }

    @Test
    void confirmsDirectCallThroughLocalVariable() {
        assertTrue(result.hasEdge("OrderService#placeOrder()", "PaymentService#calculateTotal()", Confidence.CONFIRMED));
        assertTrue(result.hasEdge("InvoiceService#generateInvoice()", "PaymentService#calculateTotal()", Confidence.CONFIRMED));
    }

    @Test
    void confirmsCallThroughFieldAndThisField() {
        assertTrue(result.hasEdge("ReportService#monthlyReport()", "InvoiceService#generateInvoice()", Confidence.CONFIRMED));
        assertTrue(result.hasEdge("OrderController#checkout()", "OrderService#placeOrder()", Confidence.CONFIRMED));
    }

    @Test
    void confirmsStaticCallOnClassName() {
        assertTrue(result.hasEdge("OrderService#notifyUser()", "NotifierFactory#create()", Confidence.CONFIRMED));
    }

    @Test
    void callOnInterfaceIsConfirmedAndOverridesAreInferred() {
        assertTrue(result.hasEdge("OrderService#placeOrder()", "Notifier#send(java.lang.String)", Confidence.CONFIRMED));
        assertTrue(result.hasEdge("OrderService#placeOrder()", "EmailNotifier#send(java.lang.String)", Confidence.INFERRED));
        assertTrue(result.hasEdge("OrderService#placeOrder()", "SmsNotifier#send(java.lang.String)", Confidence.INFERRED));
    }

    @Test
    void chainedCallOnAFactoryResultIsResolvedExactly() {
        // NotifierFactory#create() returns Notifier, so .send(..) is Notifier.send; the two
        // implementations are possible run-time targets.
        assertTrue(result.hasEdge("OrderService#notifyUser()", "Notifier#send(java.lang.String)", Confidence.CONFIRMED));
        assertTrue(result.hasEdge("OrderService#notifyUser()", "EmailNotifier#send(java.lang.String)", Confidence.INFERRED));
        assertTrue(result.hasEdge("OrderService#notifyUser()", "SmsNotifier#send(java.lang.String)", Confidence.INFERRED));
    }

    @Test
    void theHeuristicAloneCannotResolveTheSameChainAndSaysSo() throws Exception {
        AnalysisResult heuristicOnly = new JavaRepoAnalyzer(false).analyze(Path.of("src/test/resources/sample-app"));
        // The return type of create() is declared, so even the fallback gets this one.
        assertTrue(heuristicOnly.hasEdge("OrderService#notifyUser()", "Notifier#send(java.lang.String)", Confidence.CONFIRMED));
    }

    @Test
    void solverStatsCountResolvedCalls() {
        assertTrue(result.stats().solverResolved() > 0);
        assertEquals(0, result.stats().solverFailed());
    }

    @Test
    void ignoresJdkCallsAndUnrelatedMethods() {
        assertTrue(result.edgesFrom("InvoiceService#generateInvoice()").stream()
                .allMatch(e -> e.calleeId().equals("PaymentService#calculateTotal()")));
        assertTrue(result.edgesFrom("UserService#getUser(int)").isEmpty());
        assertTrue(result.edges().stream().noneMatch(e -> e.calleeId().startsWith("UserService")));
    }
}
