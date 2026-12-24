package com.repoimpact.analysis;

import com.repoimpact.model.CallEdge;
import com.repoimpact.model.Confidence;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Calls to an overloaded method should link to the overload that Java would actually pick. Checked
 * with JavaSymbolSolver, and again with the heuristic resolver alone to keep the fallback honest.
 */
class OverloadResolutionTest {

    private static AnalysisResult solver;
    private static AnalysisResult heuristic;

    @BeforeAll
    static void analyze() throws Exception {
        Path dir = Path.of("src/test/resources/overloads");
        solver = new JavaRepoAnalyzer(true).analyze(dir);
        heuristic = new JavaRepoAnalyzer(false).analyze(dir);
    }

    private static void assertSingleTarget(AnalysisResult r, String caller, String callee, Confidence confidence) {
        Set<CallEdge> edges = r.edgesFrom(caller).stream().collect(Collectors.toSet());
        assertEquals(Set.of(new CallEdge(caller, callee, confidence)), edges);
    }

    private static void assertBoth(String caller, String callee) {
        assertSingleTarget(solver, caller, callee, Confidence.CONFIRMED);
        assertSingleTarget(heuristic, caller, callee, Confidence.CONFIRMED);
    }

    @Test
    void stringLiteralPicksTheStringOverload() {
        assertBoth("Client#withString()", "Printer#print(java.lang.String)");
    }

    @Test
    void intLiteralPicksIntNotDoubleOrObject() {
        assertBoth("Client#withIntLiteral()", "Printer#print(int)");
    }

    @Test
    void doubleLiteralPicksDouble() {
        assertBoth("Client#withDoubleLiteral()", "Printer#print(double)");
    }

    @Test
    void localIntAndIntFieldPickInt() {
        assertBoth("Client#withLocalInt()", "Printer#print(int)");
        assertBoth("Client#withIntField()", "Printer#print(int)");
    }

    @Test
    void repositoryClassesPickTheMostSpecificOverload() {
        assertBoth("Client#withItem()", "Printer#print(Item)");
        assertBoth("Client#withSpecial()", "Printer#print(Special)");
    }

    @Test
    void stringConcatenationIsAString() {
        assertBoth("Client#withConcatenation()", "Printer#print(java.lang.String)");
    }

    @Test
    void aCastDecidesTheOverload() {
        assertBoth("Client#withCastNull()", "Printer#print(Item)");
    }

    @Test
    void theSolverKnowsTheReturnTypeOfAMethodCallArgument() {
        assertSingleTarget(solver, "Client#withMethodCallResult(Item)", "Printer#print(java.lang.String)", Confidence.CONFIRMED);
    }

    @Test
    void theHeuristicAloneKeepsEveryOverloadAsUnknownWhenAnArgumentIsOpaque() {
        // getClass() is not declared in the repository, so the fallback cannot type the argument;
        // it keeps all six overloads (no recall lost) but, as it cannot choose between them, labels them
        // UNKNOWN: several unsupported INFERRED links would claim more than the evidence shows (Phase 3.5 follow-up).
        Set<CallEdge> edges = heuristic.edgesFrom("Client#withOpaqueResult(Item)").stream()
                .filter(e -> e.calleeId().startsWith("Printer#print"))
                .collect(Collectors.toSet());
        assertEquals(6, edges.size());
        assertEquals(Set.of(Confidence.UNKNOWN),
                edges.stream().map(CallEdge::confidence).collect(Collectors.toSet()));
    }

    @Test
    void theHeuristicKnowsThatToStringReturnsAString() {
        // every object has toString(), so the argument type is known even for an unresolved receiver
        assertSingleTarget(heuristic, "Client#withMethodCallResult(Item)", "Printer#print(java.lang.String)", Confidence.CONFIRMED);
    }

    @Test
    void theSolverResolvesTheOpaqueArgumentToTheObjectOverload() {
        assertSingleTarget(solver, "Client#withOpaqueResult(Item)", "Printer#print(java.lang.Object)", Confidence.CONFIRMED);
    }
}
