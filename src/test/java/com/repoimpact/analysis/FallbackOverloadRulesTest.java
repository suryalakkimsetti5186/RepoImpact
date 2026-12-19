package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Java's overload rules as applied by the fallback resolver (JLS 15.12.2): widening before boxing before
 * varargs, the most specific applicable overload, null arguments, and overloads inherited from a superclass.
 * Each case is one call in its own method so that links cannot be merged between cases.
 */
class FallbackOverloadRulesTest {

    private static final Path DIR = Path.of("src/test/resources/fallback2");
    private static final String LOG = "Logger2#";

    private static void expect(AnalysisResult r, boolean solver, String caller, String callee) {
        Set<CallEdge> edges = r.edges().stream().filter(e -> e.callerId().startsWith("Caller2#" + caller + "(")).collect(Collectors.toSet());
        // the dispatch of an inherited call can add edges to overriding methods; only the call itself is checked here
        Set<String> targets = edges.stream().map(CallEdge::calleeId).collect(Collectors.toSet());
        assertEquals(Set.of(callee), targets, caller + " solver=" + solver);
        if (!solver) {
            assertEquals(Confidence.CONFIRMED, edges.iterator().next().confidence(), caller);
        }
    }

    private static void check(String caller, String callee) throws Exception {
        for (boolean solver : new boolean[] {false, true}) {
            expect(new JavaRepoAnalyzer(solver).analyze(DIR), solver, caller, callee);
        }
    }

    @Test
    void varargsMethodsAcceptAnyNumberOfTrailingArguments() throws Exception {
        check("varargsMany", LOG + "log(java.lang.String,java.lang.Object[])");
        check("sumVarargs", LOG + "sum(int[])");
    }

    @Test
    void aFixedArityOverloadBeatsVarargs() throws Exception {
        check("varargsNone", LOG + "log(java.lang.String)");
        check("fixedBeforeVarargs", LOG + "log(int,java.lang.String)");
        check("sumFixedWins", LOG + "sum(long,long)");
    }

    @Test
    void wideningIsTriedBeforeBoxing() throws Exception {
        check("wideningBeatsBoxing", LOG + "pick(long)");
        check("byteWidensToLong", LOG + "pick(long)");
        check("stringIsAnObject", LOG + "pick(java.lang.Object)");
    }

    @Test
    void nullGoesToTheMostSpecificApplicableOverload() throws Exception {
        check("nullPicksMostSpecific", LOG + "nulObj(java.lang.String)");
        check("nullToString", LOG + "nul(java.lang.String)");
    }

    @Test
    void overloadsInheritedFromASuperclassCompeteWithTheClassOwnOverloads() throws Exception {
        check("inheritedString", "Base2#send(java.lang.String)");
        check("inheritedInt", "Base2#send(int)");
        check("ownDouble", "Derived2#send(double)");
    }
}
