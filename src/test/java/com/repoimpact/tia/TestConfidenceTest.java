package com.repoimpact.tia;

import com.repoimpact.git.ChangeType;
import com.repoimpact.graph.DependencyGraph;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.repoimpact.model.Confidence.CONFIRMED;
import static com.repoimpact.model.Confidence.INFERRED;
import static com.repoimpact.model.Confidence.UNKNOWN;
import static com.repoimpact.tia.TiaFixture.changed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Confidence on hand-built graphs, where every edge's confidence is chosen by the test.
 * Nodes: test T, production A, B, and the changed production method C.
 */
class TestConfidenceTest {

    private static final String T = "t.FooTest#a()";
    private static final String A = "p.A#a()";
    private static final String B = "p.B#b()";
    private static final String C = "p.C#c()";
    private static final String TEST_FILE = "src/test/java/t/FooTest.java";

    private static CallEdge edge(String from, String to, Confidence c) {
        return new CallEdge(from, to, c);
    }

    private static TestImpact run(CallEdge... edges) {
        List<MethodNode> nodes = List.of(
                new MethodNode(T, "t.FooTest", "a", TEST_FILE, 1, 3),
                new MethodNode(A, "p.A", "a", "p/A.java", 1, 3),
                new MethodNode(B, "p.B", "b", "p/B.java", 1, 3),
                new MethodNode(C, "p.C", "c", "p/C.java", 1, 3));
        DependencyGraph graph = DependencyGraph.of(nodes, List.of(edges));
        DiscoveredTest test = new DiscoveredTest(T, "t.FooTest", "t.FooTest", null, "a", T, TEST_FILE, "t",
                TestFramework.JUNIT5, TestKind.STANDARD, List.of("Test"), false);
        TestClassInfo cls = new TestClassInfo("t.FooTest", TEST_FILE, "t", null, false, false, null,
                List.of(new TestClassInfo.DeclaredMethod(T, "a()", "a", null,
                        new TestClassInfo.TestInfo(TestFramework.JUNIT5, TestKind.STANDARD, List.of("Test"), false))),
                List.of(), null);
        TestDiscovery.Result discovery = new TestDiscovery.Result(List.of(test), Map.of("t.FooTest", cls),
                Set.of(TEST_FILE), Map.of(), List.of());
        TestImpactReport report = TestImpactEngine.compute(graph, discovery, TestMapper.map(graph, discovery),
                List.of(changed(ChangeType.MODIFIED, C)), List.of());
        return report.impacts().isEmpty() ? null : report.impacts().get(0);
    }

    @Test
    void everyEdgeConfirmedIsHigh() {
        TestImpact i = run(edge(T, A, CONFIRMED), edge(A, C, CONFIRMED));
        assertEquals(TestConfidence.HIGH, i.confidence());
        assertEquals(Recommendation.SELECTED, i.recommendation());
    }

    @Test
    void anInferredEdgeOnTheProductionSideMakesItMedium() {
        TestImpact i = run(edge(T, A, CONFIRMED), edge(A, C, INFERRED));
        assertEquals(TestConfidence.MEDIUM, i.confidence());
        assertEquals(Recommendation.SELECTED, i.recommendation(), "MEDIUM is still recommended");
    }

    @Test
    void anInferredEdgeBetweenTestAndProductionMakesItMedium() {
        TestImpact i = run(edge(T, A, INFERRED), edge(A, C, CONFIRMED));
        assertEquals(TestConfidence.MEDIUM, i.confidence());
    }

    @Test
    void anUnknownEdgeIsNeverTreatedAsConfirmed() {
        TestImpact onProduction = run(edge(T, A, CONFIRMED), edge(A, C, UNKNOWN));
        assertEquals(TestConfidence.LOW, onProduction.confidence());
        assertEquals(Recommendation.OPTIONAL, onProduction.recommendation());
        assertEquals(ImpactType.CANDIDATE, onProduction.impactType());
        assertTrue(onProduction.reason().contains("UNKNOWN"), onProduction.reason());

        TestImpact onTestSide = run(edge(T, A, UNKNOWN), edge(A, C, CONFIRMED));
        assertEquals(TestConfidence.LOW, onTestSide.confidence());
        assertEquals(Recommendation.OPTIONAL, onTestSide.recommendation());
    }

    @Test
    void theStrongestPathWins() {
        // T -> A -> C is UNKNOWN on its last step; T -> B -> C is entirely CONFIRMED.
        TestImpact i = run(edge(T, A, CONFIRMED), edge(A, C, UNKNOWN), edge(T, B, CONFIRMED), edge(B, C, CONFIRMED));
        assertEquals(TestConfidence.HIGH, i.confidence());
        assertTrue(i.path().contains(B), i.path().toString());
        assertFalse(i.path().contains(A), i.path().toString());
    }

    @Test
    void aWeakerButShorterPathDoesNotBeatAStrongerLongerOne() {
        TestImpact i = run(edge(T, C, UNKNOWN), edge(T, A, CONFIRMED), edge(A, B, CONFIRMED), edge(B, C, CONFIRMED));
        assertEquals(TestConfidence.HIGH, i.confidence());
        assertEquals(List.of(T, A, B, C), i.path());
    }

    @Test
    void aTestWhoseProductionCallsNeverReachTheChangeIsNotAffected() {
        assertEquals(null, run(edge(T, A, CONFIRMED)),
                "the test calls production code that does not reach the change, so it is neither selected nor unmapped");
    }
}
