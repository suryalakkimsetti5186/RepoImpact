package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ImplicitCallsTest {

    private static Set<CallEdge> from(AnalysisResult r, String caller) {
        return r.edgesFrom(caller).stream().collect(Collectors.toSet());
    }

    @Test
    void constructorWithoutExplicitCallReachesSuperNoArgConstructor() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(Path.of("src/test/resources/implicit"));
            assertEquals(Set.of(new CallEdge("Child#<init>()", "Parent#<init>()", Confidence.CONFIRMED)),
                    from(r, "Child#<init>()"), "solver=" + solver);
        }
    }

    @Test
    void explicitSuperCallPicksTheMatchingConstructor() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(Path.of("src/test/resources/implicit"));
        assertEquals(Set.of(new CallEdge("Child#<init>(int)", "Parent#<init>(int)", Confidence.CONFIRMED)),
                from(r, "Child#<init>(int)"));
    }

    @Test
    void conditionalArgumentWithNullIsTypedByTheOtherBranch() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(Path.of("src/test/resources/implicit"));
            Set<String> targets = from(r, "Picker#conditional(boolean)").stream()
                    .map(CallEdge::calleeId).collect(Collectors.toSet());
            assertEquals(Set.of("Picker#put(java.lang.String)"), targets, "solver=" + solver);
        }
    }

    @Test
    void overridingMethodGetsADispatchEdge() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(Path.of("src/test/resources/implicit"));
        // Reader#label() is overridden by TreeReader, so the dispatch edge is kept.
        assertEquals(Set.of(
                new CallEdge("Reader#describe()", "Reader#label()", Confidence.CONFIRMED),
                new CallEdge("Reader#describe()", "TreeReader#label()", Confidence.INFERRED)),
                from(r, "Reader#describe()"));
    }
}
