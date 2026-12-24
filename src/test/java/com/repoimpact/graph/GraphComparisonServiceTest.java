package com.repoimpact.graph;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import com.repoimpact.graph.GraphComparisonResult.ConfidenceChange;
import com.repoimpact.graph.GraphComparisonResult.DependencyChange;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphComparisonServiceTest {

    private final GraphComparisonService service = new GraphComparisonService();

    private static MethodNode m(String id) {
        return new MethodNode(id, "C", id, id + ".java", 1, 1);
    }

    private static CallEdge e(String from, String to, Confidence c) {
        return new CallEdge(from, to, c);
    }

    private static DependencyGraph graph(List<String> ids, CallEdge... edges) {
        return DependencyGraph.of(ids.stream().map(GraphComparisonServiceTest::m).toList(), List.of(edges));
    }

    private static Set<String> ids(List<MethodNode> nodes) {
        return nodes.stream().map(MethodNode::id).collect(Collectors.toSet());
    }

    private static Set<String> links(List<CallEdge> edges) {
        return edges.stream().map(x -> x.callerId() + "->" + x.calleeId()).collect(Collectors.toSet());
    }

    @Test
    void identicalGraphsHaveNoChanges() {
        DependencyGraph g = graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED));
        GraphComparisonResult r = service.compare(g, graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED)));
        assertTrue(r.isUnchanged());
        assertEquals(Set.of("a", "b"), ids(r.retainedNodes()));
        assertEquals(Set.of("a->b"), links(r.retainedEdges()));
        assertTrue(r.changedDependencies().isEmpty());
    }

    @Test
    void anAddedMethodIsReported() {
        GraphComparisonResult r = service.compare(graph(List.of("a")), graph(List.of("a", "b")));
        assertEquals(Set.of("b"), ids(r.addedNodes()));
        assertTrue(r.removedNodes().isEmpty());
        assertEquals(Set.of("a"), ids(r.retainedNodes()));
    }

    @Test
    void aDeletedMethodIsReported() {
        GraphComparisonResult r = service.compare(graph(List.of("a", "b")), graph(List.of("a")));
        assertEquals(Set.of("b"), ids(r.removedNodes()));
        assertTrue(r.addedNodes().isEmpty());
    }

    @Test
    void anAddedDependencyIsReported() {
        GraphComparisonResult r = service.compare(graph(List.of("a", "b")),
                graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED)));
        assertEquals(Set.of("a->b"), links(r.addedEdges()));
        assertTrue(r.removedEdges().isEmpty());
        assertEquals(List.of(new DependencyChange("a", List.of("b"), List.of())), r.changedDependencies());
    }

    @Test
    void aRemovedDependencyIsReported() {
        GraphComparisonResult r = service.compare(graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED)),
                graph(List.of("a", "b")));
        assertEquals(Set.of("a->b"), links(r.removedEdges()));
        assertEquals(List.of(new DependencyChange("a", List.of(), List.of("b"))), r.changedDependencies());
    }

    @Test
    void aConfidenceChangeIsNeitherAnAdditionNorARemoval() {
        GraphComparisonResult r = service.compare(
                graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED)),
                graph(List.of("a", "b"), e("a", "b", Confidence.INFERRED)));
        assertTrue(r.addedEdges().isEmpty());
        assertTrue(r.removedEdges().isEmpty());
        assertEquals(List.of(new ConfidenceChange("a", "b", Confidence.CONFIRMED, Confidence.INFERRED)), r.confidenceChanges());
        assertTrue(r.confidenceChanges().get(0).weakened());
        assertFalse(r.isUnchanged());
    }

    @Test
    void severalChangesAtOnce() {
        DependencyGraph base = graph(List.of("calc", "validate", "log", "gone"),
                e("calc", "validate", Confidence.CONFIRMED), e("calc", "log", Confidence.INFERRED), e("gone", "log", Confidence.CONFIRMED));
        DependencyGraph head = graph(List.of("calc", "process", "log", "fresh"),
                e("calc", "process", Confidence.CONFIRMED), e("calc", "log", Confidence.CONFIRMED), e("fresh", "log", Confidence.CONFIRMED));
        GraphComparisonResult r = service.compare(base, head);
        assertEquals(Set.of("process", "fresh"), ids(r.addedNodes()));
        assertEquals(Set.of("validate", "gone"), ids(r.removedNodes()));
        assertEquals(Set.of("calc", "log"), ids(r.retainedNodes()));
        assertEquals(Set.of("calc->process", "fresh->log"), links(r.addedEdges()));
        assertEquals(Set.of("calc->validate", "gone->log"), links(r.removedEdges())); // an edge of a deleted method is removed too
        assertEquals(List.of(new ConfidenceChange("calc", "log", Confidence.INFERRED, Confidence.CONFIRMED)), r.confidenceChanges());
        assertEquals(List.of(new DependencyChange("calc", List.of("process"), List.of("validate"))), r.changedDependencies());
    }

    @Test
    void emptyGraphsAndNullsAreHandled() {
        assertTrue(service.compare(DependencyGraph.empty(), DependencyGraph.empty()).isUnchanged());
        GraphComparisonResult fromNothing = service.compare(null, graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED)));
        assertEquals(Set.of("a", "b"), ids(fromNothing.addedNodes()));
        assertEquals(Set.of("a->b"), links(fromNothing.addedEdges()));
        assertTrue(fromNothing.changedDependencies().isEmpty(), "a new method has no 'changed' dependencies");
        GraphComparisonResult toNothing = service.compare(graph(List.of("a")), null);
        assertEquals(Set.of("a"), ids(toNothing.removedNodes()));
    }

    @Test
    void cyclicDependenciesAreComparedWithoutLooping() {
        DependencyGraph base = graph(List.of("a", "b", "c"),
                e("a", "b", Confidence.CONFIRMED), e("b", "a", Confidence.CONFIRMED));
        DependencyGraph head = graph(List.of("a", "b", "c"),
                e("a", "b", Confidence.CONFIRMED), e("b", "c", Confidence.CONFIRMED), e("c", "a", Confidence.CONFIRMED));
        GraphComparisonResult r = service.compare(base, head);
        assertEquals(Set.of("b->c", "c->a"), links(r.addedEdges()));
        assertEquals(Set.of("b->a"), links(r.removedEdges()));
        assertEquals(Set.of("a->b"), links(r.retainedEdges()));
    }

    @Test
    void theOriginalGraphsAreNotModified() {
        DependencyGraph base = graph(List.of("a", "b"), e("a", "b", Confidence.CONFIRMED));
        DependencyGraph head = graph(List.of("a", "c"), e("a", "c", Confidence.CONFIRMED));
        service.compare(base, head);
        assertEquals(2, base.nodeCount());
        assertEquals(1, base.edgeCount());
        assertTrue(base.contains("b"));
        assertEquals(2, head.nodeCount());
        assertEquals(1, head.edgeCount());
    }

    // ---- with real analysis of real source trees ---------------------------------

    private static Path tree(String... files) throws IOException {
        Path dir = Files.createTempDirectory("repoimpact-graph-");
        for (int i = 0; i < files.length; i += 2) {
            Path p = dir.resolve(files[i]);
            Files.createDirectories(p.getParent());
            Files.writeString(p, files[i + 1]);
        }
        return dir;
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    @Test
    void aCallThatChangedTargetShowsAsOneRemovedAndOneAddedEdge() throws Exception {
        String base = """
                package calc;
                public class Calculator {
                    void calculate() { validate(); }
                    void validate() {}
                    void process() {}
                }
                """;
        Path baseDir = tree("calc/Calculator.java", base);
        Path headDir = tree("calc/Calculator.java", base.replace("validate(); }", "process(); }"));
        try {
            AnalysisResult baseResult = new JavaRepoAnalyzer().analyze(baseDir);
            AnalysisResult headResult = new JavaRepoAnalyzer().analyze(headDir);
            GraphComparisonResult r = service.compare(baseResult, headResult);
            assertEquals(Set.of("calc.Calculator#calculate()->calc.Calculator#validate()"), links(r.removedEdges()));
            assertEquals(Set.of("calc.Calculator#calculate()->calc.Calculator#process()"), links(r.addedEdges()));
            assertTrue(r.addedNodes().isEmpty() && r.removedNodes().isEmpty());
        } finally {
            delete(baseDir);
            delete(headDir);
        }
    }

    @Test
    void addedAndDeletedFilesAppearAsAddedAndRemovedMethods() throws Exception {
        Path baseDir = tree("A.java", "public class A { void a() {} }",
                "Old.java", "public class Old { void legacy() { new A().a(); } }");
        Path headDir = tree("A.java", "public class A { void a() {} }",
                "New.java", "public class New { void fresh() { new A().a(); } }");
        try {
            GraphComparisonResult r = service.compare(new JavaRepoAnalyzer().analyze(baseDir), new JavaRepoAnalyzer().analyze(headDir));
            assertEquals(Set.of("New#fresh()"), ids(r.addedNodes()));
            assertEquals(Set.of("Old#legacy()"), ids(r.removedNodes()));
            assertEquals(Set.of("New#fresh()->A#a()"), links(r.addedEdges()));
        } finally {
            delete(baseDir);
            delete(headDir);
        }
    }

    @Test
    void anEmptyRepositoryHasAnEmptyGraph() throws Exception {
        Path empty = Files.createTempDirectory("repoimpact-empty-");
        Path headDir = tree("A.java", "public class A { void a() {} }");
        try {
            GraphComparisonResult r = service.compare(new JavaRepoAnalyzer().analyze(empty), new JavaRepoAnalyzer().analyze(headDir));
            assertEquals(Set.of("A#a()"), ids(r.addedNodes()));
            assertTrue(r.removedNodes().isEmpty());
        } finally {
            delete(empty);
            delete(headDir);
        }
    }
}
