package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three confidence levels when the solver cannot help (a library is missing):
 * CONFIRMED only for exact targets, INFERRED for a likely single target, UNKNOWN for several.
 */
class FallbackResolutionTest {

    private static AnalysisResult result;

    @BeforeAll
    static void analyze() throws Exception {
        result = new JavaRepoAnalyzer(true).analyze(Path.of("src/test/resources/unresolved"));
    }

    private static Set<CallEdge> from(String caller) {
        return result.edgesFrom(caller).stream().collect(Collectors.toSet());
    }

    @Test
    void severalPossibleTargetsAreUnknown() {
        assertEquals(Set.of(
                new CallEdge("Uses#chainOnMissingTypeSeveralCandidates()", "Processor#process()", Confidence.UNKNOWN),
                new CallEdge("Uses#chainOnMissingTypeSeveralCandidates()", "Handler#process()", Confidence.UNKNOWN)),
                from("Uses#chainOnMissingTypeSeveralCandidates()"));
    }

    @Test
    void aSingleLikelyTargetIsInferredNeverConfirmed() {
        assertEquals(Set.of(new CallEdge("Uses#chainOnMissingTypeOneCandidate()", "Handler#onlyHere()", Confidence.INFERRED)),
                from("Uses#chainOnMissingTypeOneCandidate()"));
    }

    @Test
    void aKnownReceiverWhoseArgumentCannotBeResolvedIsInferred() {
        assertEquals(Set.of(new CallEdge("Uses#knownReceiverButBrokenArgument()", "Processor#run(java.lang.String)", Confidence.INFERRED)),
                from("Uses#knownReceiverButBrokenArgument()"));
    }

    @Test
    void callsIntoTheMissingLibraryAreNotDependenciesOnTheRepository() {
        assertTrue(from("Uses#libraryCallOnly()").isEmpty());
    }

    @Test
    void anOrdinaryCallInTheSameFileIsStillConfirmedBySolver() {
        assertEquals(Set.of(new CallEdge("Uses#ordinaryResolvedCall()", "Processor#run(java.lang.String)", Confidence.CONFIRMED)),
                from("Uses#ordinaryResolvedCall()"));
    }

    @Test
    void theStatsShowWhichCallsNeededTheFallback() {
        assertTrue(result.stats().solverFailed() >= 3, "stats: " + result.stats());
        assertTrue(result.stats().solverResolved() >= 1, "stats: " + result.stats());
    }
}
