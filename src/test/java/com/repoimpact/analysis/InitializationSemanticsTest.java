package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import com.repoimpact.model.EdgeKind;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Class and object initialization: modelled as INITIALIZATION links, never as ordinary calls. */
class InitializationSemanticsTest {

    private static final Path DIR = Path.of("src/test/resources/initsemantics");

    private static Set<String> targets(AnalysisResult r, String caller, EdgeKind kind) {
        return r.edgesFrom(caller).stream().filter(e -> e.kind() == kind).map(CallEdge::calleeId).collect(Collectors.toSet());
    }

    private static Confidence confidence(AnalysisResult r, String caller, String callee) {
        return r.edgesFrom(caller).stream().filter(e -> e.calleeId().equals(callee)).map(CallEdge::confidence).findFirst().orElse(null);
    }

    @Test
    void aConstructorRunsTheInitializersOfSuperclassesThatDeclareNoConstructor() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of("init.Parent#<instance-init:1>()", "init.Grand#<field:g>()",
                            "init.Grand#<static-init:1>()"),
                    targets(r, "init.Child#<init>()", EdgeKind.INITIALIZATION), "solver=" + solver);
            assertEquals(Set.of("init.Child#work()"), targets(r, "init.Child#<init>()", EdgeKind.CALL), "solver=" + solver);
            assertEquals(Confidence.CONFIRMED, confidence(r, "init.Child#<init>()", "init.Parent#<instance-init:1>()"));
        }
    }

    @Test
    void initializersAreNeverLinkedAsOrdinaryCalls() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        for (CallEdge e : r.edges()) {
            if (e.calleeId().contains("<static-init") || e.calleeId().contains("<instance-init")
                    || e.calleeId().contains("<field:")) {
                assertTrue(e.kind() != EdgeKind.CALL || e.callerId().equals(e.calleeId()), e.toString());
            }
        }
    }

    @Test
    void aDelegatingConstructorLeavesInstanceInitializationToTheConstructorItCalls() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        Set<String> init = targets(r, "init.Child#<init>(int)", EdgeKind.INITIALIZATION);
        assertTrue(init.stream().noneMatch(t -> t.contains("<instance-init") || t.contains("<field:")), init.toString());
        assertEquals(Set.of("init.Child#<init>()"), targets(r, "init.Child#<init>(int)", EdgeKind.CALL));
    }

    @Test
    void creatingAClassWithoutConstructorsInitializesItAndItsSuperclasses() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of("init.Grand#<field:g>()", "init.Grand#<static-init:1>()"),
                    targets(r, "init.Client#make()", EdgeKind.INITIALIZATION), "solver=" + solver);
        }
    }

    @Test
    void readingAStaticFieldInitializesItsClassUnlessItIsACompileTimeConstant() throws Exception {
        for (boolean solver : new boolean[] {true, false}) {
            AnalysisResult r = new JavaRepoAnalyzer(solver).analyze(DIR);
            assertEquals(Set.of(), targets(r, "init.Client#constant()", EdgeKind.INITIALIZATION), "solver=" + solver);
            Set<String> viaField = targets(r, "init.Client#registry()", EdgeKind.INITIALIZATION);
            assertEquals(Set.of("init.Holder#<field:REG>()", "init.Holder#<static-init:1>()"), viaField, "solver=" + solver);
            // the class named in front of the dot is assumed, so this is INFERRED, not CONFIRMED
            assertEquals(Confidence.INFERRED, confidence(r, "init.Client#registry()", "init.Holder#<static-init:1>()"));
        }
    }

    @Test
    void staticInitializersStillRunWhenAStaticMethodIsCalled() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        assertTrue(targets(r, "init.Holder#build()", EdgeKind.INITIALIZATION).contains("init.Holder#<static-init:1>()"));
    }

    @Test
    void aSuperConstructorReachedThroughADefaultConstructorIsNotADirectCall() throws Exception {
        AnalysisResult r = new JavaRepoAnalyzer(true).analyze(DIR);
        // Leaf -> (Mid's default constructor, not source code) -> Base(): reported as initialization, not a call
        assertEquals(Set.of("init.Base#<init>()"), targets(r, "init.Leaf#<init>()", EdgeKind.INITIALIZATION));
        assertEquals(Set.of(), targets(r, "init.Leaf#<init>()", EdgeKind.CALL));
    }
}
