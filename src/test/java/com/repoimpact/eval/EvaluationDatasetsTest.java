package com.repoimpact.eval;

import com.repoimpact.analysis.AnalysisResult;
import com.repoimpact.analysis.JavaRepoAnalyzer;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks the hand-written expectations against the Java compiler, and the runner's arithmetic. */
class EvaluationDatasetsTest {

    private static final Path EVAL = Path.of("evaluation");

    private static List<String> scenariosWithEdges() {
        return List.of("inheritance-dispatch", "contexts-lambdas", "packages-nested", "generics-overloads", "enum-bodies",
                "wildcard-imports", "initializers", "overload-rules", "anonymous-identity", "change-moves", "record-compact", "generic-inheritance");
    }

    @Test
    void handWrittenEdgeListsAgreeWithTheCompiler() throws Exception {
        for (String name : scenariosWithEdges()) {
            Map<String, Object> spec = Json.object(Json.parse(Files.readString(EVAL.resolve("expected/" + name + ".json"))));
            Set<String> exact = new TreeSet<>();
            Set<String> possible = new TreeSet<>();
            for (Object o : Json.array(spec.get("edges"))) {
                Map<String, Object> e = Json.object(o);
                String link = e.get("caller") + " -> " + e.get("callee");
                possible.add(link);
                if ("exact".equals(e.get("kind"))) {
                    exact.add(link);
                }
            }
            Path head = EVAL.resolve("datasets/" + name + "/head");
            AnalysisResult analysis = new JavaRepoAnalyzer(true).analyze(head);
            JavacOracle.Result oracle = JavacOracle.analyze(head);
            assertTrue(oracle.compilerErrors().isEmpty(), name + ": " + oracle.compilerErrors());
            AccuracyEvaluator.Truth truth = AccuracyEvaluator.truth(analysis, oracle);
            assertEquals(new TreeSet<>(truth.possible()), possible, name + " possible links");
            assertEquals(new TreeSet<>(truth.exact()), exact, name + " exact links");
        }
    }

    @Test
    void zeroDenominatorsGiveNaNNotZeroOrErrors() {
        EvaluationRunner.Category none = new EvaluationRunner.Category("x", 0, 0, 0, 0, "");
        assertTrue(Double.isNaN(none.precision()));
        assertTrue(Double.isNaN(none.recall()));
        assertTrue(Double.isNaN(none.f1()));
        EvaluationRunner.Category missedAll = new EvaluationRunner.Category("x", 4, 0, 0, 0, "");
        assertTrue(Double.isNaN(missedAll.precision()));
        assertEquals(0.0, missedAll.recall());
        assertTrue(Double.isNaN(missedAll.f1()));
    }

    @Test
    void metricsFollowTheDefinitions() {
        EvaluationRunner.Category c = new EvaluationRunner.Category("x", 10, 8, 6, 1, "");
        assertEquals(2, c.falsePositives());
        assertEquals(4, c.falseNegatives());
        assertEquals(0.75, c.precision(), 1e-9);
        assertEquals(0.6, c.recall(), 1e-9);
        assertEquals(2 * 0.75 * 0.6 / 1.35, c.f1(), 1e-9);
    }

    @Test
    void jsonRoundTrips() {
        Map<String, Object> in = new java.util.LinkedHashMap<>();
        in.put("s", "a \"quoted\" line\nnext");
        in.put("n", 3);
        in.put("list", List.of("x", "y"));
        Object back = Json.parse(Json.write(in));
        Map<String, Object> out = Json.object(back);
        assertEquals(in.get("s"), out.get("s"));
        assertEquals(List.of("x", "y"), Json.array(out.get("list")));
    }

    @Test
    void runnerScoresAScenarioAndWritesCsv() throws Exception {
        EvaluationRunner.Report report = new EvaluationRunner(true).run(EVAL, EVAL.resolve("datasets/real"), Set.of("change-rename-move"));
        assertEquals(1, report.datasets().size());
        EvaluationRunner.DatasetResult d = report.datasets().get(0);
        assertEquals("manual", d.groundTruthKind());
        assertTrue(d.categories().stream().anyMatch(c -> c.name().equals("methodClassification")));
        String csv = EvaluationRunner.toCsv(report);
        assertTrue(csv.startsWith("dataset,groundTruth,category"));
        assertTrue(EvaluationRunner.toJson(report).contains("\"changedMethodDetection\""));
    }

    @Test
    void edgeCategoriesAddUpToTheDependencyGraph() throws Exception {
        EvaluationRunner.Report report = new EvaluationRunner(true).run(EVAL, EVAL.resolve("datasets/real"),
                Set.of("generics-overloads", "inheritance-dispatch", "contexts-lambdas", "packages-nested"));
        assertEquals(4, report.datasets().size());
        for (EvaluationRunner.DatasetResult d : report.datasets()) {
            Map<String, EvaluationRunner.Category> c = new java.util.HashMap<>();
            d.categories().forEach(x -> c.put(x.name(), x));
            EvaluationRunner.Category all = c.get("dependencyGraph");
            assertEquals(all.expected(), c.get("confirmedEdges").expected() + c.get("inferredEdges").expected(), d.name() + " expected");
            assertEquals(all.predicted(), c.get("confirmedEdges").predicted() + c.get("inferredEdges").predicted()
                    + c.get("unknownEdges").predicted(), d.name() + " predicted");
            // A real link reported at the wrong confidence level is correct overall but a false positive in its own
            // category, so per-category true positives can only add up to at most the overall figure.
            assertTrue(c.get("confirmedEdges").truePositives() + c.get("inferredEdges").truePositives()
                    <= all.truePositives(), d.name() + " true positives");
        }
    }
}
