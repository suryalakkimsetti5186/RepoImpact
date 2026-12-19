package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Overload choice when the argument or parameter types come from the JDK: the JDK's own type hierarchy decides
 * (StringWriter is an Appendable but not a Type), for any JDK class, not for particular ones.
 */
class JdkSubtypeTest {

    private static final Path DIR = Path.of("src/test/resources/jdktypes");

    private static Set<CallEdge> edges(AnalysisResult r, String caller) {
        return r.edges().stream().filter(e -> e.callerId().startsWith("Caller3#" + caller + "(")
                && e.calleeId().startsWith("Sink#")).collect(Collectors.toSet());
    }

    private static void single(String caller, String callee) throws Exception {
        for (boolean solver : new boolean[] {false, true}) {
            Set<CallEdge> found = edges(new JavaRepoAnalyzer(solver).analyze(DIR), caller);
            assertEquals(Set.of(callee), found.stream().map(CallEdge::calleeId).collect(Collectors.toSet()), caller + " solver=" + solver);
        }
    }

    @Test
    void aStringWriterIsAnAppendableButNotAType() throws Exception {
        single("stringWriterIsAnAppendable", "Sink#write(java.lang.Object,java.lang.Appendable)");
        Set<CallEdge> heuristic = edges(new JavaRepoAnalyzer(false).analyze(DIR), "stringWriterIsAnAppendable");
        assertEquals(Confidence.CONFIRMED, heuristic.iterator().next().confidence());
    }

    @Test
    void aStringIsACharSequenceButNotANumber() throws Exception {
        single("stringIsACharSequence", "Sink#put(java.lang.CharSequence)");
    }

    @Test
    void aPrimitiveBoxesToItsJdkInterfaces() throws Exception {
        single("intBoxesToComparable", "Sink#order(java.lang.Comparable)");
    }

    @Test
    void aRepositoryClassImplementingAJdkInterfaceMatchesIt() throws Exception {
        single("repoClassImplementsAJdkInterface", "Sink#run(java.lang.Runnable)");
    }

    @Test
    void theMostSpecificOfRepositoryAndJdkParametersWins() throws Exception {
        single("mostSpecificJdkAndRepoParameters", "Sink#write(Node,java.io.Writer)");
    }

    @Test
    void aJdkClassIsNeverPassedWhereARepositoryClassIsExpected() throws Exception {
        single("jdkClassIsNeverARepoClass", "Sink#accept(java.io.Writer)");
    }

    @Test
    void aLibraryParentClassKeepsBothOverloadsAsUnknown() throws Exception {
        // Weird extends a class from a library we cannot see: it might implement Runnable or Appendable
        Set<CallEdge> found = edges(new JavaRepoAnalyzer(false).analyze(DIR), "unresolvableLibraryParentLeavesItOpen");
        assertEquals(Set.of("Sink#run(java.lang.Runnable)", "Sink#run(java.lang.Appendable)"),
                found.stream().map(CallEdge::calleeId).collect(Collectors.toSet()));
        assertTrue(found.stream().allMatch(e -> e.confidence() == Confidence.UNKNOWN), found.toString());
    }
}
