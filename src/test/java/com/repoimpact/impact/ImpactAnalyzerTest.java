package com.repoimpact.impact;

import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.impact.ImpactAnalyzer.Traversal;
import com.repoimpact.impact.ImpactedMethod.Relationship;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImpactAnalyzerTest {

    private static final ImpactAnalyzer analyzer = new ImpactAnalyzer();
    private static DependencyGraph sampleGraph;

    @BeforeAll
    static void loadSampleApp() throws Exception {
        sampleGraph = DependencyGraph.from(new JavaRepoAnalyzer().analyze(Path.of("src/test/resources/sample-app")));
    }

    // ---- hand-made graphs ----------------------------------------------------

    private static MethodNode node(String id) {
        return new MethodNode(id, "C" + id, id, id + ".java", 1, 1);
    }

    private static CallEdge calls(String caller, String callee) {
        return new CallEdge(caller, callee, Confidence.CONFIRMED);
    }

    /** The example from the project document: A calls B, B calls C and D, D calls E. */
    private static DependencyGraph documentGraph() {
        return DependencyGraph.of(
                List.of(node("A"), node("B"), node("C"), node("D"), node("E")),
                List.of(calls("A", "B"), calls("B", "C"), calls("B", "D"), calls("D", "E")));
    }

    private static Set<String> ids(List<ImpactedMethod> methods) {
        return methods.stream().map(ImpactedMethod::methodId).collect(Collectors.toSet());
    }

    @Test
    void changingAMethodImpactsItsCallersTransitively() {
        ImpactResult r = analyzer.analyze(documentGraph(), List.of("E"), Traversal.BFS);
        assertEquals(Set.of("D"), ids(r.direct()));
        assertEquals(Set.of("B", "A"), ids(r.indirect()));
        assertEquals(List.of("D", "B", "A"), r.impacted().stream().map(ImpactedMethod::methodId).toList());
        assertEquals(List.of("E", "D", "B", "A"), r.impacted().get(2).path());
        assertEquals(3, r.impacted().get(2).distance());
    }

    @Test
    void changingALeafCallerImpactsNothing() {
        ImpactResult r = analyzer.analyze(documentGraph(), List.of("A"), Traversal.BFS);
        assertTrue(r.impacted().isEmpty());
    }

    @Test
    void branchingGraphFindsAllCallers() {
        ImpactResult r = analyzer.analyze(documentGraph(), List.of("C"), Traversal.BFS);
        assertEquals(Set.of("B"), ids(r.direct()));
        assertEquals(Set.of("A"), ids(r.indirect()));
    }

    @Test
    void cyclesTerminateAndDoNotReportTheChangedMethod() {
        DependencyGraph g = DependencyGraph.of(
                List.of(node("X"), node("Y")),
                List.of(calls("X", "Y"), calls("Y", "X")));
        for (Traversal t : Traversal.values()) {
            ImpactResult r = analyzer.analyze(g, List.of("X"), t);
            assertEquals(Set.of("Y"), ids(r.impacted()));
        }
    }

    @Test
    void bfsAndDfsFindTheSameMethods() {
        for (String changed : List.of("C", "D", "E")) {
            Set<String> bfs = ids(analyzer.analyze(documentGraph(), List.of(changed), Traversal.BFS).impacted());
            Set<String> dfs = ids(analyzer.analyze(documentGraph(), List.of(changed), Traversal.DFS).impacted());
            assertEquals(bfs, dfs);
        }
    }

    @Test
    void shortestChainWinsWhenSeveralExist() {
        // T has two callers; the top method calls T directly and also through M.
        DependencyGraph g = DependencyGraph.of(
                List.of(node("T"), node("M"), node("TOP")),
                List.of(calls("M", "T"), calls("TOP", "M"), calls("TOP", "T")));
        ImpactedMethod top = analyzer.analyze(g, List.of("T"), Traversal.BFS).impacted().stream()
                .filter(m -> m.methodId().equals("TOP")).findFirst().orElseThrow();
        assertEquals(Relationship.DIRECT, top.relationship());
        assertEquals(1, top.distance());
    }

    @Test
    void severalChangedMethodsAreCombined() {
        ImpactResult r = analyzer.analyze(documentGraph(), List.of("C", "E"), Traversal.BFS);
        assertEquals(Set.of("B", "D"), ids(r.direct()));
        assertEquals(Set.of("A"), ids(r.indirect()));
    }

    @Test
    void unknownMethodIdsAreReportedNotIgnored() {
        ImpactResult r = analyzer.analyze(documentGraph(), List.of("E", "Nope"), Traversal.BFS);
        assertEquals(List.of("Nope"), r.notFound());
        assertEquals(List.of("E"), r.changedMethodIds());
    }

    // ---- the sample app -----------------------------------------------------

    @Test
    void sampleApp_changingCalculateTotalMatchesTheExpectedImpact() {
        ImpactResult r = analyzer.analyze(sampleGraph, List.of("PaymentService#calculateTotal()"), Traversal.BFS);
        assertEquals(Set.of("OrderService#placeOrder()", "InvoiceService#generateInvoice()"), ids(r.direct()));
        assertEquals(Set.of("ReportService#monthlyReport()", "OrderController#checkout()"), ids(r.indirect()));
        assertTrue(r.impacted().stream().allMatch(m -> m.confidence() == Confidence.CONFIRMED));
        assertEquals(Set.of("OrderService", "InvoiceService", "ReportService", "OrderController"), r.impactedClasses());
        assertEquals(Set.of("OrderService.java", "InvoiceService.java", "ReportService.java", "OrderController.java"),
                r.impactedFiles());
    }

    @Test
    void sampleApp_chainIsExplained() {
        ImpactResult r = analyzer.analyze(sampleGraph, List.of("PaymentService#calculateTotal()"), Traversal.BFS);
        ImpactedMethod report = r.impacted().stream()
                .filter(m -> m.methodId().equals("ReportService#monthlyReport()")).findFirst().orElseThrow();
        assertEquals(List.of("PaymentService#calculateTotal()", "InvoiceService#generateInvoice()",
                "ReportService#monthlyReport()"), report.path());
    }

    @Test
    void sampleApp_unrelatedMethodImpactsNothing() {
        ImpactResult r = analyzer.analyze(sampleGraph, List.of("UserService#getUser(int)"), Traversal.BFS);
        assertTrue(r.impacted().isEmpty());
    }

    @Test
    void sampleApp_uncertainEdgesLowerTheConfidence() {
        ImpactResult r = analyzer.analyze(sampleGraph, List.of("EmailNotifier#send(java.lang.String)"), Traversal.BFS);
        ImpactedMethod placeOrder = r.impacted().stream()
                .filter(m -> m.methodId().equals("OrderService#placeOrder()")).findFirst().orElseThrow();
        assertEquals(Confidence.INFERRED, placeOrder.confidence());
        ImpactedMethod checkout = r.impacted().stream()
                .filter(m -> m.methodId().equals("OrderController#checkout()")).findFirst().orElseThrow();
        assertEquals(Relationship.INDIRECT, checkout.relationship());
        assertEquals(Confidence.INFERRED, checkout.confidence()); // weakest link on the chain
    }
}
