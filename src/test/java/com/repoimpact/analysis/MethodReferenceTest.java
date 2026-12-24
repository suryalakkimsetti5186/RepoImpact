package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Method references. JavaParser 3.26 could not resolve {@code this::m} as the argument of a call on a collection
 * ({@code options.getOptionGroups().forEach(this::addOptionGroup)} in Commons CLI), and the analyzer had no fallback for
 * a method reference the solver gave up on, so the edge was silently lost. {@code new JavaRepoAnalyzer(false)} never
 * uses the solver, which reproduces "the solver failed" for every reference; JavaParser 3.17 also fails on
 * {@code variable::m} (it reads the variable as a type), so those are covered in both modes.
 */
class MethodReferenceTest {

    private static final Path DIR = Path.of("src/test/resources/methodrefs");

    private static Map<String, Confidence> from(boolean solver, String callerPrefix) throws Exception {
        Map<String, Confidence> out = new TreeMap<>();
        List<String> seen = new ArrayList<>();
        for (CallEdge e : new JavaRepoAnalyzer(solver).analyze(DIR).edges()) {
            if (e.callerId().startsWith(callerPrefix) && !e.calleeId().startsWith("java")) {
                seen.add(e.callerId() + " -> " + e.calleeId());
                out.put(e.calleeId(), e.confidence());
            }
        }
        assertEquals(new TreeSet<>(seen).size(), seen.size(), "no duplicate edges: " + seen);
        return out;
    }

    private static void targets(String callerPrefix, Set<String> expected) throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            assertEquals(expected, from(solver, callerPrefix).keySet(), callerPrefix + " solver=" + solver);
        }
    }

    @Test
    void aBoundMethodReferenceOnThisIsACall() throws Exception {
        targets("Example#caller(", Set.of("Example#target(java.lang.String)"));
    }

    @Test
    void theChainedCollectionPatternOfOptionsAddOptions() throws Exception {
        // other.getGroups().forEach(this::addGroup): both the chained call and the reference are edges of addAll
        targets("Opts#addAll(", Set.of("Opts#getGroups()", "Opts#addGroup(Group)"));
    }

    @Test
    void aReferenceTheSolverCouldNotResolveStillGetsItsEdge() throws Exception {
        // no solver = the solver failed on every reference: the single candidate is the answer
        assertEquals(Confidence.CONFIRMED, from(false, "Opts#addAll(").get("Opts#addGroup(Group)"));
        assertEquals(Confidence.CONFIRMED, from(false, "Refs#viaInstance(").get("Util#inst(java.lang.String)"));
        // with the solver on, JavaParser 3.17 gives up on variable::m (fallback, INFERRED) while 3.26 resolves it
        // (CONFIRMED): either way the edge exists and is not UNKNOWN
        Confidence c = from(true, "Refs#viaInstance(").get("Util#inst(java.lang.String)");
        assertTrue(c == Confidence.CONFIRMED || c == Confidence.INFERRED, "solver on: " + c);
    }

    @Test
    void superReferenceReachesOnlyTheSuperclassMethod() throws Exception {
        targets("Derived#viaSuper(", Set.of("Base#hello()"));
    }

    @Test
    void thisReferenceReachesTheOwnOverride() throws Exception {
        targets("Derived#viaThis(", Set.of("Derived#hello()"));
    }

    @Test
    void qualifiedThisReferenceReachesTheEnclosingInstance() throws Exception {
        targets("Outer.Inner#go(", Set.of("Outer#work(java.lang.String)"));
    }

    @Test
    void staticAndInstanceReferencesOnTypesAndVariables() throws Exception {
        targets("Refs#viaStatic(", Set.of("Util#stat(java.lang.String)"));
        targets("Refs#viaInstance(", Set.of("Util#inst(java.lang.String)"));
    }

    @Test
    void referencesInsideChainsAndLambdasBelongToTheEnclosingMethod() throws Exception {
        targets("Refs#chained(", Set.of("Example#target(java.lang.String)"));
        targets("Refs#insideLambda(", Set.of("Example#target(java.lang.String)"));
    }

    @Test
    void aConstructorReferenceIsAConstructorCall() throws Exception {
        targets("Refs#constructorReference(", Set.of("Widget#<init>()"));
    }

    @Test
    void severalOverloadsOfTheReferencedNameAreAllUnknownWhenNothingPicksOne() throws Exception {
        String one = "Util#clash(java.lang.String)";
        String two = "Util#clash(java.lang.String,int)";
        // without the solver the functional interface that would pick one overload is unknown: honest UNKNOWN, never CONFIRMED
        Map<String, Confidence> fallback = from(false, "Refs#overloaded(");
        assertEquals(Set.of(one, two), fallback.keySet());
        assertTrue(fallback.values().stream().allMatch(c -> c == Confidence.UNKNOWN), "no solver: " + fallback);
        // with the solver: JavaParser 3.26 picks the overload the target type needs (one edge, not UNKNOWN);
        // JavaParser 3.17 gives up and the fallback keeps both as UNKNOWN. The right overload is always present.
        Map<String, Confidence> solver = from(true, "Refs#overloaded(");
        assertTrue(solver.containsKey(one), "solver on: " + solver);
        if (solver.size() == 1) {
            assertTrue(solver.get(one) != Confidence.UNKNOWN, "solver on: " + solver);
        } else {
            assertEquals(Set.of(one, two), solver.keySet());
            assertTrue(solver.values().stream().allMatch(c -> c == Confidence.UNKNOWN), "solver on: " + solver);
        }
    }
}
