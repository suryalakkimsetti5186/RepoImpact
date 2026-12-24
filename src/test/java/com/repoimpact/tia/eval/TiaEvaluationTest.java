package com.repoimpact.tia.eval;

import com.repoimpact.tia.eval.TiaEvaluator.Evaluation;
import com.repoimpact.tia.eval.TiaEvaluator.ScenarioResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Phase 5 evaluation against ground truth taken from real executions (JDI trace of each test).
 * The thresholds below are the project targets for selection quality that this suite can actually measure;
 * the dispatch-traps project is excluded from the precision targets because it is built to contain static
 * over-approximation, and is checked separately.
 */
class TiaEvaluationTest {

    private static Evaluation evaluation;

    @BeforeAll
    static void run() throws Exception {
        assumeTrue(ToolProvider.getSystemJavaCompiler() != null, "needs a JDK to compile the scenario projects");
        Path tia = Path.of("evaluation", "tia");
        assumeTrue(Files.isDirectory(tia.resolve("scenarios")), "run from the project root");
        evaluation = new TiaEvaluator().evaluate(tia.resolve("scenarios"));
        Path results = tia.resolve("results");
        Files.createDirectories(results);
        Files.writeString(results.resolve("latest.md"), TiaEvaluator.markdown(evaluation));
    }

    private static List<ScenarioResult> of(boolean trapsOnly) {
        return evaluation.scenarios().stream().filter(r -> r.project().equals("dispatch-traps") == trapsOnly).toList();
    }

    @Test
    void everyTestRanWithoutErrorsUnderTheTracer() {
        assertEquals(List.of(), evaluation.problems());
    }

    @Test
    void groundTruthIsNotEmptyOverall() {
        // an empty ground truth would make every metric meaningless (this happened once while building the tracer)
        int truth = evaluation.scenarios().stream().mapToInt(ScenarioResult::truth).sum();
        assertTrue(truth > 40, "ground truth tests: " + truth);
        assertTrue(evaluation.scenarios().size() >= 19);
    }

    @Test
    void conservativeModeMissesNothingOnTheStraightforwardProjects() {
        for (ScenarioResult r : of(false)) {
            assertEquals(0, r.conservative().falseNegative(), r.project() + "/" + r.name());
        }
    }

    @Test
    void selectiveModeMeetsPrecisionAndRecallTargetsOnTheStraightforwardProjects() {
        Map<String, Object> t = TiaEvaluator.totals(of(false), true);
        assertTrue((Double) t.get("precision") >= 0.90, "precision " + t.get("precision"));
        assertTrue((Double) t.get("recall") >= 0.95, "recall " + t.get("recall"));
    }

    @Test
    void highConfidenceIsNeverWrongOnTheStraightforwardProjects() {
        for (ScenarioResult r : of(false)) {
            assertEquals(0, r.incorrectHigh(), r.project() + "/" + r.name());
        }
    }

    @Test
    void dispatchTrapsAreFoundByConservativeModeAndTheirCostIsReportedNotHidden() {
        List<ScenarioResult> traps = of(true);
        assertEquals(0, traps.stream().mapToInt(r -> r.conservative().falseNegative()).sum(),
                "conservative mode must still contain every test that really ran the change");
        // The reflective call is only a LOW candidate, so selective mode misses it. That is by design.
        ScenarioResult reflective = traps.stream().filter(r -> r.name().equals("reflective-hook")).findFirst().orElseThrow();
        assertEquals(1, reflective.selective().falseNegative());
        assertEquals(0, reflective.selective().selected());
        // A branch the test does not take still gives a statically CONFIRMED path: HIGH means "a path exists".
        ScenarioResult branch = traps.stream().filter(r -> r.name().equals("slow-branch")).findFirst().orElseThrow();
        assertTrue(branch.incorrectHigh() >= 1);
    }

    @Test
    void unreferencedMethodSelectsNothingInSelectiveMode() {
        ScenarioResult r = evaluation.scenarios().stream().filter(s -> s.name().equals("unreferenced-method"))
                .findFirst().orElseThrow();
        assertEquals(0, r.truth());
        assertEquals(0, r.selective().selected());
    }

    @Test
    void testSelectionReducesTheRunInSelectiveMode() {
        double mean = (Double) TiaEvaluator.totals(evaluation.scenarios(), true).get("meanReduction");
        assertTrue(mean > 0.5, "mean reduction " + mean);
    }
}
