package com.repoimpact.analysis;

import com.repoimpact.model.AnalysisContextType;
import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.MethodNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnumConstantBodyTest {

    private static final Path DIR = Path.of("src/test/resources/enums");

    private static MethodNode method(AnalysisResult r, String id) {
        return r.methods().stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
    }

    private static Set<String> callees(AnalysisResult r, String caller) {
        return r.edgesFrom(caller).stream().map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    @Test
    void methodsInConstantBodiesGetStableIdsNamedAfterTheConstant() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            for (String id : new String[] {
                    "com.acme.Operation$ADD#execute(int,int)",
                    "com.acme.Operation$MULTIPLY#execute(int,int)",
                    "com.acme.Operation$MULTIPLY#helper(int)",
                    "com.acme.Operation$NEGATE#execute(int,int)"}) {
                MethodNode m = method(r, id);
                assertNotNull(m, id + " solver=" + solver);
                assertEquals(AnalysisContextType.ANONYMOUS_METHOD, m.context());
                assertTrue(m.startLine() > 0 && m.startColumn() > 0);
            }
            // a constant without a body is not a class of its own, and the enum's own methods are untouched
            assertNotNull(method(r, "com.acme.Operation#calculate(int,int)"));
            assertEquals(null, method(r, "com.acme.Operation$ADD#calculate(int,int)"));
        }
    }

    @Test
    void sameMethodNameInDifferentConstantsDoesNotCollide() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        long executes = r.methods().stream().filter(m -> m.name().equals("execute")).count();
        assertEquals(4, executes); // abstract + ADD + MULTIPLY + NEGATE
        assertEquals(r.methods().size(), r.methods().stream().map(MethodNode::id).distinct().count());
    }

    @Test
    void callsInsideConstantBodiesReachTheEnumAndTheBodyItself() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of("com.acme.Operation#calculate(int,int)"),
                    callees(r, "com.acme.Operation$ADD#execute(int,int)"), "solver=" + solver);
            assertEquals(Set.of("com.acme.Operation$MULTIPLY#helper(int)"),
                    callees(r, "com.acme.Operation$MULTIPLY#execute(int,int)"), "solver=" + solver);
            assertEquals(Set.of("com.acme.Operation#calculate(int,int)"),
                    callees(r, "com.acme.Operation$MULTIPLY#helper(int)"), "solver=" + solver);
            assertEquals(Set.of("com.acme.Operation#fallback(int)"),
                    callees(r, "com.acme.Operation$NEGATE#execute(int,int)"), "solver=" + solver);
        }
    }

    @Test
    void callingTheAbstractMethodReachesEveryOverrideAsInferred() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        Set<CallEdge> edges = r.edgesFrom("com.acme.Runner#run(com.acme.Operation)").stream().collect(Collectors.toSet());
        assertEquals(Set.of(
                new CallEdge("com.acme.Runner#run(com.acme.Operation)", "com.acme.Operation#execute(int,int)", Confidence.CONFIRMED),
                new CallEdge("com.acme.Runner#run(com.acme.Operation)", "com.acme.Operation$ADD#execute(int,int)", Confidence.INFERRED),
                new CallEdge("com.acme.Runner#run(com.acme.Operation)", "com.acme.Operation$MULTIPLY#execute(int,int)", Confidence.INFERRED),
                new CallEdge("com.acme.Runner#run(com.acme.Operation)", "com.acme.Operation$NEGATE#execute(int,int)", Confidence.INFERRED)),
                edges);
    }

    @Test
    void changingOneConstantBodyImpactsItsCallersButNotTheOtherConstants() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        Set<String> callers = r.edges().stream()
                .filter(e -> e.calleeId().equals("com.acme.Operation$ADD#execute(int,int)"))
                .map(CallEdge::callerId).collect(Collectors.toSet());
        assertEquals(Set.of("com.acme.Runner#run(com.acme.Operation)", "com.acme.Runner#viaAdd()"), callers);
    }
}
