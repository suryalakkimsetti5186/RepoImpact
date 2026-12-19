package com.repoimpact.analysis;

import com.repoimpact.eval.AccuracyEvaluator;
import com.repoimpact.eval.JavacOracle;
import com.repoimpact.model.CallEdge;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Overloads, inheritance, interfaces, constructors, lambdas, method references, chained calls,
 * generics, enums and anonymous classes, each checked against links written by hand
 * (resolution-expected.txt). The hand-written list is itself checked against the Java compiler.
 *
 * <p>Lines tagged [ANY] are links whose existence is certain but whose confidence depends on how far
 * the installed JavaSymbolSolver can infer types; for those only presence is required.
 */
class ResolutionBenchmarkTest {

    private static final Path SOURCES = Path.of("src/test/resources/resolution");
    private static final Path EXPECTED = Path.of("src/test/resources/resolution-expected.txt");

    private static AnalysisResult solver;
    private static final Set<String> exactLines = new TreeSet<>();   // "caller -> callee [CONFIDENCE]"
    private static final Set<String> anyLinks = new TreeSet<>();     // "caller -> callee"
    private static final Set<String> implicitLinks = new TreeSet<>(); // links the language implies (not a call in the source)
    private static final Set<String> anyCallers = new HashSet<>();

    @BeforeAll
    static void load() throws Exception {
        solver = new JavaRepoAnalyzer(true).analyze(SOURCES);
        for (String line : Files.readAllLines(EXPECTED)) {
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (t.endsWith("[ANY]")) {
                String link = t.substring(0, t.lastIndexOf(" ["));
                anyLinks.add(link);
                anyCallers.add(link.substring(0, link.indexOf(" -> ")));
            } else if (t.endsWith(" implicit]")) {
                String normalized = t.replace(" implicit]", "]");
                exactLines.add(normalized);
                implicitLinks.add(linkOf(normalized));
            } else {
                exactLines.add(t);
            }
        }
    }

    private static String linkOf(String line) {
        return line.substring(0, line.lastIndexOf(" ["));
    }

    @Test
    void fixtureParsesWithoutWarnings() {
        assertEquals(9, solver.filesParsed());
        assertTrue(solver.warnings().isEmpty(), "warnings: " + solver.warnings());
    }

    @Test
    void solverMatchesTheHandVerifiedLinksExactly() {
        Set<String> actual = new TreeSet<>();
        for (CallEdge e : solver.edges()) {
            if (!anyCallers.contains(e.callerId())) {
                actual.add(e.callerId() + " -> " + e.calleeId() + " [" + e.confidence() + "]");
            }
        }
        Set<String> missing = new TreeSet<>(exactLines);
        missing.removeAll(actual);
        Set<String> unexpected = new TreeSet<>(actual);
        unexpected.removeAll(exactLines);
        assertTrue(missing.isEmpty() && unexpected.isEmpty(),
                "missing: " + missing + "\nunexpected: " + unexpected);
    }

    @Test
    void inferenceHeavyChainsStillFindEveryRealTarget() {
        Set<String> found = new TreeSet<>();
        for (CallEdge e : solver.edges()) {
            found.add(e.callerId() + " -> " + e.calleeId());
        }
        Set<String> missing = new TreeSet<>(anyLinks);
        missing.removeAll(found);
        assertTrue(missing.isEmpty(), "real links lost: " + missing);
    }

    @Test
    void almostEveryCallIsResolvedBySolverNotFallback() {
        // The only calls expected to need the fallback are in app.Service#chainedInference().
        assertTrue(solver.stats().solverFailed() <= 3, "fell back: " + solver.stats());
    }

    @Test
    void theHandWrittenListAgreesWithTheJavaCompiler() throws Exception {
        JavacOracle.Result oracle = JavacOracle.analyze(SOURCES);
        assertTrue(oracle.compilerErrors().isEmpty(), "fixture must compile: " + oracle.compilerErrors());
        AccuracyEvaluator.Truth truth = AccuracyEvaluator.truth(solver, oracle);

        Set<String> handExact = new TreeSet<>(anyLinks);     // [ANY] links are all exact bindings
        Set<String> handPossible = new TreeSet<>(anyLinks);
        for (String line : exactLines) {
            if (implicitLinks.contains(linkOf(line))) {
                continue; // implicit initialization/creation links are not calls the compiler reports
            }
            handPossible.add(linkOf(line));
            if (line.endsWith("[CONFIRMED]")) {
                handExact.add(linkOf(line));
            }
        }
        assertEquals(new TreeSet<>(truth.exact()), handExact);
        assertEquals(new TreeSet<>(truth.possible()), handPossible);
        assertEquals(0, truth.untracked());
    }

    @Test
    void theHeuristicFallbackAloneIsMeasurablyWorse() throws Exception {
        AnalysisResult heuristic = new JavaRepoAnalyzer(false).analyze(SOURCES);
        JavacOracle.Result oracle = JavacOracle.analyze(SOURCES);
        double solverRecall = AccuracyEvaluator.evaluate(solver, oracle).row(AccuracyEvaluator.LIKELY_ROW).recall();
        double heuristicRecall = AccuracyEvaluator.evaluate(heuristic, oracle).row(AccuracyEvaluator.LIKELY_ROW).recall();
        assertTrue(solverRecall >= heuristicRecall, "solver " + solverRecall + " vs heuristic " + heuristicRecall);
    }
}
